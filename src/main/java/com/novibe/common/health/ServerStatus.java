package com.novibe.common.health;

public record ServerStatus(String ip, HealthStatus status, double availability, int order) {
}
