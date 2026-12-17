package net.domcraft.exchange;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** Strict, all-or-nothing catalog. Disabled examples are never read. */
public record Catalog(UUID revision, Map<String, Product> products) {
    public record Product(String id, String name, String provider, String itemId, int quantity,
                          long price, String permission, long dailyLimit, long initialStock) {}
    public static Catalog empty() { return new Catalog(UUID.randomUUID(), Map.of()); }
    private static Map<?, ?> map(Object x) {
        if (!(x instanceof Map<?, ?> m)) throw new IllegalArgumentException("mapping required");
        return m;
    }
    private static void keys(Map<?, ?> m, String... allowed) {
        Set<String> set = Set.of(allowed);
        for (Object k : m.keySet()) if (!(k instanceof String) || !set.contains(k))
            throw new IllegalArgumentException("unknown key: " + k);
    }
    private static String string(Map<?, ?> m, String key) {
        Object value = m.get(key);
        if (!(value instanceof String s) || s.isBlank()) throw new IllegalArgumentException(key + " required");
        return s;
    }
    private static long positive(Object v, long max) {
        if (!(v instanceof Integer || v instanceof Long)) throw new IllegalArgumentException("integer required");
        long n = ((Number)v).longValue();
        if (n <= 0 || n > max) throw new IllegalArgumentException("positive integer out of range");
        return n;
    }
    private static long limit(Object v) { return "unlimited".equals(v) ? -1 : positive(v, Long.MAX_VALUE); }
    public static Catalog load(Path file) throws IOException {
        LoaderOptions options = new LoaderOptions(); options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(0); options.setCodePointLimit(262144);
        try (Reader reader = Files.newBufferedReader(file)) {
            Map<?, ?> root = map(new Yaml(new SafeConstructor(options)).load(reader));
            keys(root, "schema-version", "products");
            if (!Integer.valueOf(1).equals(root.get("schema-version"))) throw new IllegalArgumentException("schema-version must be 1");
            Map<String, Product> result = new LinkedHashMap<>();
            for (var e : map(root.get("products")).entrySet()) {
                if (!(e.getKey() instanceof String id) || !id.matches("[a-z0-9][a-z0-9_-]{0,63}"))
                    throw new IllegalArgumentException("invalid product id");
                Map<?, ?> p = map(e.getValue());
                keys(p, "enabled", "name", "provider", "item-id", "quantity", "price-yen", "permission", "daily-limit", "stock-mode", "initial-stock");
                if (!(p.get("enabled") instanceof Boolean enabled)) throw new IllegalArgumentException("enabled boolean required");
                if (!enabled) continue;
                String mode = string(p, "stock-mode");
                long stock = switch(mode) {
                    case "finite" -> positive(p.get("initial-stock"), Long.MAX_VALUE);
                    case "unlimited" -> { if (p.containsKey("initial-stock")) throw new IllegalArgumentException("unlimited stock cannot have initial-stock"); yield -1; }
                    default -> throw new IllegalArgumentException("unknown stock-mode");
                };
                String permission = string(p, "permission");
                if (!permission.matches("[a-z0-9_.-]+")) throw new IllegalArgumentException("invalid permission");
                result.put(id, new Product(id, string(p,"name"), string(p,"provider"), string(p,"item-id"),
                    (int)positive(p.get("quantity"),4096), positive(p.get("price-yen"),9007199254740991L),
                    permission, limit(p.get("daily-limit")), stock));
            }
            if (result.size() > 45) throw new IllegalArgumentException("maximum 45 products");
            return new Catalog(UUID.randomUUID(), Collections.unmodifiableMap(result));
        }
    }
}
