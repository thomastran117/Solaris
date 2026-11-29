package backend.testutil;

import backend.services.intf.CacheService;

import java.time.Clock;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * Single-threaded, in-memory {@link CacheService} for unit tests that care about the
 * resulting cache state rather than individual calls. TTLs are honoured against the
 * supplied time source, so tests can advance a {@link MutableClock} past an expiry.
 */
public class InMemoryCacheService implements CacheService {

    private record Entry(String value, long expiresAtMillis) {}

    private final Map<String, Entry> values = new HashMap<>();
    private final Map<String, Set<String>> sets = new HashMap<>();
    private final Map<String, Long> setExpiry = new HashMap<>();
    private final LongSupplier now;

    public InMemoryCacheService() {
        this(Clock.systemUTC());
    }

    public InMemoryCacheService(Clock clock) {
        this.now = clock::millis;
    }

    private long expiry(long ttlSeconds) {
        return ttlSeconds > 0 ? now.getAsLong() + ttlSeconds * 1000 : Long.MAX_VALUE;
    }

    private Entry live(String key) {
        Entry e = values.get(key);
        if (e != null && e.expiresAtMillis() <= now.getAsLong()) {
            values.remove(key);
            return null;
        }
        return e;
    }

    private Set<String> liveSet(String key) {
        Long exp = setExpiry.get(key);
        if (exp != null && exp <= now.getAsLong()) {
            sets.remove(key);
            setExpiry.remove(key);
        }
        return sets.get(key);
    }

    @Override public String get(String key) {
        Entry e = live(key);
        return e == null ? null : e.value();
    }

    @Override public void set(String key, String value, long ttlSeconds) {
        values.put(key, new Entry(value, expiry(ttlSeconds)));
    }

    @Override public void set(String key, String value) {
        set(key, value, 0);
    }

    @Override public Boolean delete(String key) {
        boolean removed = values.remove(key) != null;
        removed |= sets.remove(key) != null;
        setExpiry.remove(key);
        return removed;
    }

    @Override public boolean exists(String key) {
        return live(key) != null || liveSet(key) != null;
    }

    @Override public long getTtlSeconds(String key) {
        Entry e = live(key);
        if (e == null) return -2;
        if (e.expiresAtMillis() == Long.MAX_VALUE) return -1;
        return (e.expiresAtMillis() - now.getAsLong()) / 1000;
    }

    @Override public void setAdd(String setKey, String member) {
        setAdd(setKey, member, 0);
    }

    @Override public void setAdd(String setKey, String member, long ttlSeconds) {
        Set<String> s = liveSet(setKey);
        if (s == null) {
            s = new HashSet<>();
            sets.put(setKey, s);
        }
        s.add(member);
        setExpiry.put(setKey, expiry(ttlSeconds));
    }

    @Override public Set<String> setMembers(String setKey) {
        Set<String> s = liveSet(setKey);
        return s == null ? Set.of() : Set.copyOf(s);
    }

    @Override public Long setRemove(String setKey, String... members) {
        Set<String> s = liveSet(setKey);
        if (s == null) return 0L;
        long removed = 0;
        for (String m : members) {
            if (s.remove(m)) removed++;
        }
        return removed;
    }

    @Override public String getAndDelete(String key) {
        Entry e = live(key);
        values.remove(key);
        return e == null ? null : e.value();
    }

    @Override public long deleteByPattern(String pattern) {
        Pattern regex = Pattern.compile(Pattern.quote(pattern).replace("*", "\\E.*\\Q"));
        int before = values.size();
        values.keySet().removeIf(k -> regex.matcher(k).matches());
        return before - values.size();
    }

    @Override public boolean tryLock(String lockKey, String lockValue, long ttlSeconds) {
        if (live(lockKey) != null) return false;
        set(lockKey, lockValue, ttlSeconds);
        return true;
    }

    @Override public void unlock(String lockKey, String lockValue) {
        Entry e = live(lockKey);
        if (e != null && e.value().equals(lockValue)) values.remove(lockKey);
    }

    @Override public long incrementWithTtl(String key, long ttlSeconds) {
        Entry e = live(key);
        long next = e == null ? 1 : Long.parseLong(e.value()) + 1;
        values.put(key, new Entry(Long.toString(next), e == null ? expiry(ttlSeconds) : e.expiresAtMillis()));
        return next;
    }

    /** All live string keys; for asserting that no raw secret appears in the cache. */
    public Set<String> keys() {
        Set<String> out = new HashSet<>();
        for (String k : Set.copyOf(values.keySet())) {
            if (live(k) != null) out.add(k);
        }
        out.addAll(sets.keySet());
        return out;
    }
}
