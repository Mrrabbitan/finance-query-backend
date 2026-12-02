package cn.tower.finance.identity;

import java.util.Set;

public record Actor(String subject, Set<String> ledgers, boolean governance) {
    public Actor {
        ledgers = Set.copyOf(ledgers);
    }
}
