package com.mdt.maritime.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Slows down password guessing. After {@value #MAX_PER_USER} wrong passwords for one username within 15 minutes, or
 * {@value #MAX_PER_ADDRESS} from one address, signing in is refused until the oldest of them is 15 minutes old, even
 * with the right password. Unknown usernames count the same, so a refusal does not tell which names exist. Kept in
 * memory: the server runs as one, and a restart only gives a guesser a fresh 15 minutes.
 */
@Slf4j
@Component
public class LoginAttempts {

    static final int MAX_PER_USER = 5;
    static final int MAX_PER_ADDRESS = 50;
    static final Duration WINDOW = Duration.ofMinutes(15);
    /** Past this many names and addresses, those with nothing recent are forgotten. */
    private static final int MAX_KEYS = 100_000;

    private final Clock clock;
    private final Map<String, Deque<Instant>> failures = new ConcurrentHashMap<>();

    public LoginAttempts() {
        this(Clock.systemUTC());
    }

    LoginAttempts(Clock clock) {
        this.clock = clock;
    }

    /** How long this username and address must wait before trying again; zero when they may try now. */
    Duration waitFor(String username, String address) {
        Instant now = clock.instant();
        Duration user = waitFor(userKey(username), MAX_PER_USER, now);
        Duration from = waitFor(addressKey(address), MAX_PER_ADDRESS, now);
        return user.compareTo(from) >= 0 ? user : from;
    }

    void failed(String username, String address) {
        Instant now = clock.instant();
        if (failures.size() > MAX_KEYS) {
            failures.values().removeIf(d -> {
                synchronized (d) {
                    prune(d, now);
                    return d.isEmpty();
                }
            });
        }
        count(userKey(username), MAX_PER_USER, now, "for user " + printable(username));
        count(addressKey(address), MAX_PER_ADDRESS, now, "from " + printable(address));
    }

    void succeeded(String username) {
        failures.remove(userKey(username));
    }

    /** Forgets every failure; for tests. */
    public void clear() {
        failures.clear();
    }

    private void count(String key, int max, Instant now, String who) {
        Deque<Instant> d = failures.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (d) {
            prune(d, now);
            d.addLast(now);
            if (d.size() == max) {
                log.warn("Signing in {} refused for {} minutes after {} wrong passwords", who, WINDOW.toMinutes(), max);
            }
        }
    }

    private Duration waitFor(String key, int max, Instant now) {
        Deque<Instant> d = failures.get(key);
        if (d == null) {
            return Duration.ZERO;
        }
        synchronized (d) {
            prune(d, now);
            return d.size() < max ? Duration.ZERO : Duration.between(now, d.peekFirst().plus(WINDOW));
        }
    }

    private static void prune(Deque<Instant> d, Instant now) {
        while (!d.isEmpty() && !d.peekFirst().plus(WINDOW).isAfter(now)) {
            d.removeFirst();
        }
    }

    private static String userKey(String username) {
        String name = username == null ? "" : username.strip().toLowerCase(Locale.ROOT);
        return "user:" + (name.length() > 100 ? name.substring(0, 100) : name);
    }

    private static String addressKey(String address) {
        return "address:" + address;
    }

    /** Typed names go into the log: keep out line breaks and other control characters. */
    private static String printable(String text) {
        String s = text == null ? "" : text.replaceAll("\\p{Cntrl}", "?");
        return s.length() > 60 ? s.substring(0, 60) + "…" : s;
    }
}
