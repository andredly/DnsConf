package com.novibe.dns.next_dns;

import com.novibe.common.base_structures.BypassRoute;
import com.novibe.common.base_structures.HostsLine;
import com.novibe.common.data_sources.HostsOverrideListsLoader;
import com.novibe.common.util.DataParser;
import com.novibe.common.util.Log;
import org.springframework.stereotype.Service;
import org.springframework.context.annotation.Primary;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.StructuredTaskScope;
import java.util.function.Predicate;

@Service
@Primary
public class GeoHideHostsOverrideListsLoader extends HostsOverrideListsLoader {

    private static final Set<String> ALLOWED_GROUPS = Set.of(
            "google gemini ai",
            "chatgpt (openai) ai",
            "claude ai",
            "cursor ai",
            "deepl",
            "elevenlabs ai",
            "windsurf",
            "grok ai",
            "reve",
            "dola ai",
            "manus",
            "openrouter ai",
            "trae.ai",
            "camel ai",
            "cerebras ai",
            "adobe ai",
            "genspark ai",
            "groq ai",
            "hume ai",
            "kaleido ai",
            "meta ai",
            "monica",
            "opencode ai");

    @Override
    @SuppressWarnings("preview")
    public List<BypassRoute> fetchWebsites(List<String> urls) {
        try (var scope = StructuredTaskScope.open()) {
            List<StructuredTaskScope.Subtask<String>> requests = new ArrayList<>();
            urls.stream()
                    .map(url -> scope.fork(() -> fetchList(url)))
                    .forEach(requests::add);
            scope.join();

            Set<BypassRoute> routes = new LinkedHashSet<>();
            Map<String, Integer> groupCounts = new LinkedHashMap<>();
            for (StructuredTaskScope.Subtask<String> request : requests) {
                addAllowedRoutes(routes, groupCounts, request.get());
            }
            groupCounts.forEach((group, count) -> {
                Log.common("GeoHide tag #%s: %s records".formatted(group, count));
            });
            if (groupCounts.isEmpty()) {
                Log.common("GeoHide tags: no matching records");
            }
            return new ArrayList<>(routes);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(exception);
        }
    }

    private void addAllowedRoutes(Set<BypassRoute> routes, Map<String, Integer> groupCounts, String source) {
        String currentGroup = null;
        for (String rawLine : DataParser.splitByEol(source).toList()) {
            String line = rawLine.strip();
            if (line.isBlank()) {
                continue;
            }
            if (DataParser.isComment(line)) {
                currentGroup = line.substring(1).strip().toLowerCase(Locale.ROOT);
                continue;
            }
            if (!isAllowedGroup(currentGroup)) {
                continue;
            }
            HostsLine hostsLine = DataParser.parseHostsLine(line.toLowerCase(Locale.ROOT));
            if (hostsLine != null && filterRelatedLines().test(hostsLine)) {
                if (routes.add(toObject(hostsLine))) {
                    groupCounts.merge(currentGroup, 1, Integer::sum);
                }
            }
        }
    }

    private static boolean isAllowedGroup(String group) {
        return group != null && ALLOWED_GROUPS.contains(group);
    }
}
