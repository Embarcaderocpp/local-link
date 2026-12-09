import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import javax.tools.ToolProvider;

/** Build all JPMS modules and combine their packages into one double-clickable desktop JAR. */
class Build {
    public static void main(String[] args) throws Exception {
        Path build = Path.of("build"), dist = Path.of("dist");
        Files.createDirectories(build);
        Files.createDirectories(dist);
        Path classes = Files.createTempDirectory(build, "classes-");
        Path staged = Files.createTempFile(dist, "locallink-", ".tmp");
        try {
            int code = ToolProvider.getSystemJavaCompiler().run(null, null, null, "--release", "21", "-encoding", "UTF-8",
                    "--module-source-path", "modules", "-d", classes.toString(), "-m", "locallink.app");
            if (code != 0) throw new IllegalStateException("Compilation failed");
            Manifest manifest = new Manifest();
            manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
            manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "locallink.app.Main");
            try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(staged), manifest);
                 var files = Files.walk(classes)) {
                for (Path path : files.filter(Files::isRegularFile).sorted().toList()) {
                    if (path.getFileName().toString().equals("module-info.class")) continue;
                    Path relative = classes.relativize(path);
                    String name = relative.subpath(1, relative.getNameCount()).toString().replace('\\', '/');
                    jar.putNextEntry(new JarEntry(name));
                    Files.copy(path, jar);
                    jar.closeEntry();
                }
            }
            Files.move(staged, dist.resolve("locallink.jar"), StandardCopyOption.REPLACE_EXISTING);
            System.out.println("Ready: dist/locallink.jar");
        } finally {
            Files.deleteIfExists(staged);
            try (var files = Files.walk(classes)) {
                for (Path p : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            }
        }
    }
}
