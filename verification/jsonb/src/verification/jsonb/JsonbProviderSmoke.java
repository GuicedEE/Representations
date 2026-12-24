package verification.jsonb;

import jakarta.json.bind.Jsonb;
import jakarta.json.bind.JsonbBuilder;
import jakarta.json.bind.JsonbConfig;
import jakarta.json.bind.JsonbException;
import jakarta.json.bind.adapter.JsonbAdapter;
import jakarta.json.bind.annotation.JsonbProperty;
import jakarta.json.bind.annotation.JsonbTransient;
import jakarta.json.bind.config.PropertyNamingStrategy;
import jakarta.json.bind.spi.JsonbProvider;

import java.math.BigDecimal;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

/**
 * Standalone check for a clean runtime. Mode {@code provider} requires exactly one Eclipse Yasson provider
 * of the expected version and exercises binding of types, adapters, naming, annotations and errors. Mode
 * {@code missing} requires that no provider is visible and that the API fails with a JsonbException.
 */
public final class JsonbProviderSmoke {
    private static final String YASSON_PROVIDER = "org.eclipse.yasson.JsonBindingProvider";

    public static class Order {
        public String label;
        public BigDecimal total;
        public List<String> tags = new ArrayList<>();
        @JsonbProperty("order_code")
        public String code;
        @JsonbTransient
        public String secret;
        public Money price;

        public Order() {
        }
    }

    public static class Money {
        public long cents;
        public String currency;

        public Money() {
        }

        public Money(long cents, String currency) {
            this.cents = cents;
            this.currency = currency;
        }
    }

    public record Point(int x, int y) {
    }

    public static final class MoneyAdapter implements JsonbAdapter<Money, String> {
        @Override
        public String adaptToJson(Money money) {
            return money.cents + " " + money.currency;
        }

        @Override
        public Money adaptFromJson(String text) {
            String[] parts = text.split(" ");
            return new Money(Long.parseLong(parts[0]), parts[1]);
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            throw new IllegalArgumentException("usage: <provider|missing> [expected provider version]");
        }
        boolean named = JsonbProviderSmoke.class.getModule().isNamed();
        System.out.println("mode=" + args[0] + " runtime=" + (named ? "module-path" : "class-path"));
        Class.forName("com.guicedee.modules.services.jsonrepresentation.ObjectBinderKeys");
        switch (args[0]) {
            case "provider" -> provider(args.length > 1 ? args[1] : null);
            case "missing" -> missing();
            default -> throw new IllegalArgumentException("Unknown mode " + args[0]);
        }
        System.out.println("PASS " + args[0]);
    }

    private static void provider(String expectedVersion) throws Exception {
        List<JsonbProvider> providers = new ArrayList<>();
        ServiceLoader.load(JsonbProvider.class).forEach(providers::add);
        check(providers.size() == 1, "Expected exactly one JSON-B provider, found " + providers.size());
        Class<?> implementation = providers.get(0).getClass();
        check(implementation.getName().equals(YASSON_PROVIDER), "Unexpected provider " + implementation.getName());
        check(JsonbProvider.provider().getClass() == implementation, "JsonbProvider.provider() selected another class");

        String version = version(implementation);
        System.out.println("provider=" + implementation.getName() + " version=" + version
                + " location=" + implementation.getProtectionDomain().getCodeSource().getLocation());
        if (expectedVersion != null) {
            check(expectedVersion.equals(version), "Provider version " + version + " is not " + expectedVersion);
        }
        if (implementation.getModule().isNamed()) {
            check(implementation.getModule().getName().equals("org.eclipse.yasson"), "Unexpected provider module");
        }

        try (Jsonb jsonb = JsonbBuilder.create()) {
            check(jsonb.getClass().getName().startsWith("org.eclipse.yasson."), "Builder did not produce a Yasson Jsonb");
            Order order = new Order();
            order.label = "caf\u00e9 \"special\"";
            order.total = new BigDecimal("9007199254740993.125");
            order.tags.add("a");
            order.tags.add("b");
            order.code = "X-1";
            order.secret = "hidden";
            String json = jsonb.toJson(order);
            check(json.equals("{\"label\":\"caf\u00e9 \\\"special\\\"\",\"order_code\":\"X-1\","
                    + "\"tags\":[\"a\",\"b\"],\"total\":9007199254740993.125}"), "Unexpected JSON: " + json);
            Order back = jsonb.fromJson(json, Order.class);
            check(order.label.equals(back.label) && order.total.equals(back.total) && order.tags.equals(back.tags)
                    && "X-1".equals(back.code) && back.secret == null, "Round trip changed the document");
            check(jsonb.fromJson("{\"x\":1,\"y\":2}", Point.class).equals(new Point(1, 2)), "Record binding failed");
            check(jsonb.fromJson("[1,2,3]", new ArrayList<Integer>() { }.getClass().getGenericSuperclass()).toString()
                    .equals("[1, 2, 3]"), "Generic list binding failed");
            expectError(() -> jsonb.fromJson("{\"label\":", Order.class), "Malformed JSON");
            expectError(() -> jsonb.fromJson("{\"total\":\"abc\"}", Order.class), "Type mismatch");
        }

        JsonbConfig config = new JsonbConfig()
                .withPropertyNamingStrategy(PropertyNamingStrategy.LOWER_CASE_WITH_UNDERSCORES)
                .withAdapters(new MoneyAdapter());
        try (Jsonb jsonb = JsonbBuilder.create(config)) {
            Order order = new Order();
            order.price = new Money(1250, "ZAR");
            String json = jsonb.toJson(order);
            check(json.contains("\"price\":\"1250 ZAR\""), "Adapter was not applied: " + json);
            check(jsonb.fromJson("{\"price\":\"7 EUR\"}", Order.class).price.cents == 7, "Adapter read failed");
            check(jsonb.toJson(new Point(3, 4)).equals("{\"x\":3,\"y\":4}"), "Naming strategy changed simple names");
        }
    }

    private static void missing() {
        check(!ServiceLoader.load(JsonbProvider.class).iterator().hasNext(), "A JSON-B provider is visible");
        JsonbException first = expectError(JsonbBuilder::create, "JsonbBuilder.create() without a provider");
        JsonbException second = expectError(JsonbProvider::provider, "JsonbProvider.provider() without a provider");
        System.out.println("missing-provider failure: " + first.getClass().getName() + ": " + first.getMessage());
        check(second.getMessage() != null, "Missing provider failure has no message");
    }

    private static JsonbException expectError(Action action, String what) {
        try {
            action.run();
        } catch (JsonbException expected) {
            System.out.println(what + " raised " + expected.getClass().getSimpleName());
            return expected;
        } catch (Throwable other) {
            throw new AssertionError(what + " raised " + other, other);
        }
        throw new AssertionError(what + " did not fail");
    }

    private static String version(Class<?> implementation) throws Exception {
        Module module = implementation.getModule();
        if (module.isNamed() && module.getDescriptor().rawVersion().isPresent()) {
            return module.getDescriptor().rawVersion().get();
        }
        URL location = implementation.getProtectionDomain().getCodeSource().getLocation();
        try (JarFile jar = new JarFile(java.nio.file.Path.of(location.toURI()).toFile())) {
            Manifest manifest = jar.getManifest();
            return manifest.getMainAttributes().getValue("Bundle-Version");
        }
    }

    private static void check(boolean valid, String message) {
        if (!valid) {
            throw new AssertionError(message);
        }
    }

    @FunctionalInterface
    private interface Action {
        void run() throws Exception;
    }

    private JsonbProviderSmoke() {
    }
}
