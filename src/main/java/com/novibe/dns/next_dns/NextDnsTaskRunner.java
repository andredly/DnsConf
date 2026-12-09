package com.novibe.dns.next_dns;

import com.novibe.common.DnsTaskRunner;
import com.novibe.common.base_structures.BypassRoute;
import com.novibe.common.health.ServerStatus;
import com.novibe.common.health.StatusPageHealthClient;
import com.novibe.common.util.DonorDnsUtils;
import com.novibe.common.util.EnvParser;
import com.novibe.common.util.Log;
import com.novibe.dns.next_dns.http.dto.request.CreateRewriteDto;
import com.novibe.dns.next_dns.http.dto.response.rewrite.RewriteDto;
import com.novibe.dns.next_dns.service.GeoHideServerSelector;
import com.novibe.dns.next_dns.service.NextDnsDenyService;
import com.novibe.dns.next_dns.service.NextDnsRewriteService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import java.util.LinkedHashMap;

import static com.novibe.common.config.EnvironmentVariables.BLOCK;
import static com.novibe.common.config.EnvironmentVariables.REDIRECT;
import static com.novibe.common.config.EnvironmentVariables.HEALTH_CHECK_URL;
import static java.util.Objects.nonNull;

@Service
@RequiredArgsConstructor
public class NextDnsTaskRunner extends DnsTaskRunner {

    private static final int MAX_REWRITES = 500;

    private final NextDnsRewriteService nextDnsRewriteService;
    private final NextDnsDenyService nextDnsDenyService;
    private final StatusPageHealthClient statusPageHealthClient;
    private final GeoHideServerSelector geoHideServerSelector;
    private final GeoHideHostsOverrideListsLoader geoHideHostsOverrideListsLoader;

    @Override
    public void greetingMessage() {
        Log.global("Setting up Profile " + dnsProfile.number() + " (NextDNS)");
        Log.common("""
                Script behaviour: old BLOCK/REDIRECT settings are about to be updated via provided BLOCK/REDIRECT sources.
                - if no sources provided, then all NextDNS settings will be removed.
                - each line is mapped to an IP–domain pair; lines that cannot be parsed are skipped.
                - if provided only one type of sources, related settings will be updated; another type remain untouched.
                - if EXCLUDE_REDIRECT domains provided, they will affect both existing and new redirect rules.
                NextDNS api rate limiter reset config: 60 seconds after the last request""");
    }

    @Override
    protected void process() {
        List<String> blockSources = EnvParser.parse(BLOCK);
        if (!blockSources.isEmpty()) {
            Log.step("Obtain block lists from %s sources".formatted(blockSources.size()));
            List<String> blocks = blockListsLoader.fetchWebsites(blockSources);
            Log.step("Prepare denylist");
            List<String> filteredBlocklist = nextDnsDenyService.omitExistingDenys(blocks);
            Log.common("Prepared %s domains to block".formatted(filteredBlocklist.size()));
            Log.step("Save denylist");
            nextDnsDenyService.saveDenyList(filteredBlocklist);
        } else {
            Log.fail("No block sources provided");
        }

        List<String> rewriteSources = EnvParser.parse(REDIRECT);
        if (!rewriteSources.isEmpty()) {

            Log.step("Obtain rewrite lists from %s sources".formatted(rewriteSources.size()));
            List<BypassRoute> overrides = geoHideHostsOverrideListsLoader.fetchWebsites(rewriteSources);

            if (nonNull(dnsProfile.donorDns())) {
                Log.step("Replace IP of domains via IPs from " + dnsProfile.donorDns());
                DonorDnsUtils.replaceIPs(overrides, dnsProfile);
            }

            Log.step("Fetch existing rewrites");
            List<RewriteDto> existingRewrites = nextDnsRewriteService.getExistingRewrites();

            Log.step("Select operational GeoHide server from status page");
            if (HEALTH_CHECK_URL == null || HEALTH_CHECK_URL.isBlank()) {
                throw com.novibe.common.exception.UserInputException.noStackTrace(
                        "HEALTH_CHECK_URL is required for NextDNS redirect synchronization");
            }
            Map<String, ServerStatus> servers;
            try {
                servers = statusPageHealthClient.fetchServerStatuses(HEALTH_CHECK_URL);
            } catch (Exception exception) {
                throw com.novibe.common.exception.UserInputException.noStackTrace(
                        "Failed to load GeoHide status page: " + exception.getMessage());
            }
            ServerStatus selectedServer;
            try {
                selectedServer = geoHideServerSelector.select(servers.values(), overrides);
            } catch (com.novibe.common.exception.UserInputException exception) {
                List<String> regionalSources = regionalSources(rewriteSources);
                if (regionalSources.isEmpty()) {
                    throw exception;
                }
                Log.step("Obtain regional GeoHide rewrite list");
                overrides.addAll(geoHideHostsOverrideListsLoader.fetchWebsites(regionalSources));
                selectedServer = geoHideServerSelector.select(servers.values(), overrides);
            }
            ServerStatus chosenServer = selectedServer;
            Log.common("Selected GeoHide server %s (availability %.2f%%)"
                    .formatted(chosenServer.ip(), chosenServer.availability()));
            overrides.removeIf(route -> !chosenServer.ip().equals(route.ip()));

            Log.step("Prepare rewrites");
            Map<String, CreateRewriteDto> requests = nextDnsRewriteService.buildNewRewrites(
                    overrides, List.of(), Map.of(), false);
            if (requests.size() > MAX_REWRITES) {
                Log.fail("Rewrite list contains %s records; keeping the first %s"
                        .formatted(requests.size(), MAX_REWRITES));
                Map<String, CreateRewriteDto> limitedRequests = new LinkedHashMap<>();
                requests.entrySet().stream()
                        .limit(MAX_REWRITES)
                        .forEach(entry -> limitedRequests.put(entry.getKey(), entry.getValue()));
                requests = limitedRequests;
            }
            List<CreateRewriteDto> createRewriteDtos = nextDnsRewriteService.cleanupForSynchronization(
                    requests, existingRewrites);

            Log.step("Save rewrites");
            nextDnsRewriteService.saveRewrites(createRewriteDtos);
        } else {
            Log.fail("No rewrite sources provided");
        }

        if (blockSources.isEmpty() && rewriteSources.isEmpty()) {
            Log.step("Remove settings");
            nextDnsDenyService.removeAll();
            nextDnsRewriteService.removeAll();
        }
    }

    private static List<String> regionalSources(List<String> sources) {
        List<String> regionalSources = new ArrayList<>();
        for (String source : sources) {
            String marker = "/hosts/hosts";
            if (!source.contains(marker)) {
                continue;
            }
            regionalSources.add(source.replace(marker, "/hosts/eu/hosts"));
            regionalSources.add(source.replace(marker, "/hosts/us/hosts"));
        }
        return regionalSources;
    }

    @Override
    protected void finishMessage() {
        Log.global("Profile " + dnsProfile.number() + " (NextDNS) set up successfully");
    }
}
