// SPDX-License-Identifier: Apache-2.0
// Writes the profile of a simulated older host (openbukkit-jvm's OPENBUKKIT_OLDER_HOST): the
// header file as it is, then one line "entry <registry> <entry>" for each entry of the registries
// an older Paper API lists in its generated key classes (io.papermc.paper.registry.keys.*Keys).
// Usage: java -cp <older paper-api jar>:<its libraries> scripts/OlderHost.java <header> <out> <older paper-api jar>
// (the older API first on the class path: its classes win).

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.jar.JarFile;

public final class OlderHost {
    private static final String KEYS = "io/papermc/paper/registry/keys/";

    public static void main(String[] args) throws Exception {
        List<String> out = new ArrayList<>(Files.readAllLines(Path.of(args[0])));
        TreeSet<String> entries = new TreeSet<>();
        Class<?> typedKey = Class.forName("io.papermc.paper.registry.TypedKey");
        {
            try (JarFile file = new JarFile(args[2])) {
                for (var e = file.entries(); e.hasMoreElements(); ) {
                    String name = e.nextElement().getName();
                    if (!name.startsWith(KEYS)
                            || !name.endsWith("Keys.class")
                            || name.indexOf('/', KEYS.length()) >= 0) {
                        continue;
                    }
                    Class<?> keys =
                            Class.forName(name.substring(0, name.length() - 6).replace('/', '.'));
                    for (Field f : keys.getFields()) {
                        if (Modifier.isStatic(f.getModifiers()) && typedKey.isAssignableFrom(f.getType())) {
                            Object key = f.get(null);
                            Object registry = typedKey.getMethod("registryKey").invoke(key);
                            Object registryKey = Class.forName("io.papermc.paper.registry.RegistryKey")
                                    .getMethod("key")
                                    .invoke(registry);
                            entries.add("entry " + asString(registryKey) + " "
                                    + asString(typedKey.getMethod("key").invoke(key)));
                        }
                    }
                }
            }
        }
        if (entries.isEmpty()) {
            throw new IllegalStateException("no registry keys on the class path");
        }
        out.addAll(entries);
        Files.write(Path.of(args[1]), out);
        System.out.println("older host profile: " + entries.size() + " registry entries in " + args[1]);
    }

    private static String asString(Object key) throws Exception {
        return (String) Class.forName("net.kyori.adventure.key.Key")
                .getMethod("asString")
                .invoke(key);
    }
}
