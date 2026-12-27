package fixture.bridge;

import java.util.concurrent.CompletableFuture;

public interface Handler {
    record Result(int status, String value, String trace) {}

    CompletableFuture<Result> handle(String name, Integer count, CompletableFuture<String> signal);
}
