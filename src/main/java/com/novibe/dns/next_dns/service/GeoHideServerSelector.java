package com.novibe.dns.next_dns.service;

import com.novibe.common.base_structures.BypassRoute;
import com.novibe.common.exception.UserInputException;
import com.novibe.common.health.HealthStatus;
import com.novibe.common.health.ServerStatus;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.Comparator;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class GeoHideServerSelector {

    public ServerStatus select(Collection<ServerStatus> servers, Collection<BypassRoute> routes) {
        Set<String> routeIps = routes.stream()
                .map(BypassRoute::ip)
                .collect(Collectors.toSet());

        return servers.stream()
                .filter(server -> server.status() == HealthStatus.UP)
                .filter(server -> routeIps.contains(server.ip()))
                .max(Comparator.comparingDouble(ServerStatus::availability)
                        .thenComparingInt(server -> -server.order()))
                .orElseThrow(() -> UserInputException.noStackTrace(
                        "No operational GeoHide server from the status page exists in the hosts source"));
    }
}
