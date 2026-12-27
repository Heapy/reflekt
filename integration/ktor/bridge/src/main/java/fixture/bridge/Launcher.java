package fixture.bridge;

import java.lang.module.ModuleFinder;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Set;

/** Only the Java bridge is shared. In particular Kotlin's cached ReflectionFactory stays loader-local. */
public final class Launcher {
    private static URLClassLoader open(Path root, boolean modular) throws Exception {
        var urls = new ArrayList<URL>();
        try (var files = Files.list(root)) {
            for (var file : files.sorted().toList()) {
                if (!modular || !file.getFileName().toString().equals(root.getFileName() + ".jar")) {
                    urls.add(file.toUri().toURL());
                }
            }
        }
        return new URLClassLoader(urls.toArray(URL[]::new), Handler.class.getClassLoader());
    }

    // Put the application JAR in a real JPMS layer. Its resolved library classpath remains private.
    private static ClassLoader layer(Path root, ClassLoader libraries, boolean modular) {
        if (!modular) return libraries;
        var finder = ModuleFinder.of(root.resolve(root.getFileName() + ".jar"));
        var name = finder.findAll().iterator().next().descriptor().name();
        var boot = ModuleLayer.boot();
        var config = boot.configuration().resolve(finder, ModuleFinder.of(), Set.of(name));
        return boot.defineModulesWithOneLoader(config, libraries).findLoader(name);
    }

    public static void main(String[] args) throws Exception {
        Path apps = Path.of(args[0]);
        String engine = args[1];
        boolean modular = args[2].equals("jpms");
        if (Launcher.class.getModule().isNamed() != modular) throw new AssertionError("Wrong launch");
        var thread = Thread.currentThread();
        var context = thread.getContextClassLoader();
        var hostPath = apps.resolve("server");
        var pluginPath = apps.resolve(engine);
        try (var hostLibs = open(hostPath, modular); var pluginLibs = open(pluginPath, modular)) {
            var host = layer(hostPath, hostLibs, modular);
            var plugin = layer(pluginPath, pluginLibs, modular);
            thread.setContextClassLoader(host);
            var server = host.loadClass("web.Transport").asSubclass(Server.class).getConstructor().newInstance();
            var handler = plugin.loadClass("handlers.Plugin").asSubclass(Handler.class)
                    .getConstructor(boolean.class).newInstance(engine.startsWith("generated"));
            if (server.getClass().getModule().isNamed() != modular || handler.getClass().getModule().isNamed() != modular ||
                    server.getClass().getClassLoader() != host || handler.getClass().getClassLoader() != plugin ||
                    host.loadClass("kotlin.Unit") == plugin.loadClass("kotlin.Unit")) throw new AssertionError("Shared code");
            server.run(handler);
        } finally {
            thread.setContextClassLoader(context);
        }
    }
}
