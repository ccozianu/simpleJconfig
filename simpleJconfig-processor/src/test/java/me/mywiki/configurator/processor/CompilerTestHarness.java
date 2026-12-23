package me.mywiki.configurator.processor;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;

import org.eclipse.jdt.internal.compiler.tool.EclipseCompiler;

/**
 * Shared JSR 269 test compilation harness supporting both {@code javac} and Eclipse {@code ecj}.
 */
final class CompilerTestHarness {

    enum CompilerBackend {
        JAVAC {
            @Override
            JavaCompiler createCompiler() {
                return ToolProvider.getSystemJavaCompiler();
            }
        },
        ECJ {
            @Override
            JavaCompiler createCompiler() {
                return new EclipseCompiler();
            }
        };

        abstract JavaCompiler createCompiler();
    }

    record CompileResult(
            boolean success,
            List<String> errorMessages,
            List<String> warningMessages,
            Path classOutputDir,
            Path generatedSourceDir) {
        boolean hasErrorContaining(String fragment) {
            return errorMessages.stream().anyMatch(m -> m.contains(fragment));
        }

        boolean hasWarningContaining(String fragment) {
            return warningMessages.stream().anyMatch(m -> m.contains(fragment));
        }
    }

    private CompilerTestHarness() {
    }

    static CompileResult compile(
            CompilerBackend backend,
            Path tempDir,
            String className,
            String source,
            List<String> extraOptions) throws IOException {
        Map<String, String> files = new LinkedHashMap<>();
        files.put(className, source);
        return compileFiles(backend, tempDir, files, extraOptions, null);
    }

    static CompileResult compileFiles(
            CompilerBackend backend,
            Path tempDir,
            Map<String, String> sourcesByFqcn,
            List<String> extraOptions,
            Path extraClasspathDir) throws IOException {
        JavaCompiler compiler = backend.createCompiler();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        Path outDir = Files.createTempDirectory(tempDir, "classes");
        Path genDir = Files.createTempDirectory(tempDir, "generated");

        StringWriter compilerOut = new StringWriter();
        try (StandardJavaFileManager fm = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            fm.setLocationFromPaths(StandardLocation.CLASS_OUTPUT, List.of(outDir));
            fm.setLocationFromPaths(StandardLocation.SOURCE_OUTPUT, List.of(genDir));

            List<JavaFileObject> units = new ArrayList<>(sourcesByFqcn.size());
            if (backend == CompilerBackend.ECJ) {
                // ECJ's file manager resolves multi-round source URIs reliably when backed by real paths.
                Path srcDir = Files.createTempDirectory(tempDir, "src");
                List<Path> writtenPaths = new ArrayList<>(sourcesByFqcn.size());
                for (Map.Entry<String, String> entry : sourcesByFqcn.entrySet()) {
                    Path file = srcDir.resolve(entry.getKey().replace('.', '/') + ".java");
                    Files.createDirectories(file.getParent());
                    Files.writeString(file, entry.getValue(), StandardCharsets.UTF_8);
                    writtenPaths.add(file);
                }
                for (JavaFileObject jfo : fm.getJavaFileObjectsFromPaths(writtenPaths)) {
                    units.add(jfo);
                }
            } else {
                for (Map.Entry<String, String> entry : sourcesByFqcn.entrySet()) {
                    final String srcText = entry.getValue();
                    units.add(new SimpleJavaFileObject(
                            URI.create("string:///" + entry.getKey().replace('.', '/') + ".java"),
                            JavaFileObject.Kind.SOURCE) {
                        @Override
                        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                            return srcText;
                        }
                    });
                }
            }

            String classpath = System.getProperty("java.class.path");
            if (extraClasspathDir != null) {
                classpath = extraClasspathDir + System.getProperty("path.separator") + classpath;
            }

            List<String> options = new ArrayList<>();
            options.add("-classpath");
            options.add(classpath);
            options.addAll(adaptOptions(backend, extraOptions));

            JavaCompiler.CompilationTask task = compiler.getTask(
                    new PrintWriter(compilerOut), fm, diagnostics, options, null, units);
            task.setProcessors(List.of(new SimpleJConfigProcessor()));
            boolean ok = Boolean.TRUE.equals(task.call());

            List<String> errors = new ArrayList<>();
            List<String> warnings = new ArrayList<>();
            for (Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
                if (d.getKind() == Diagnostic.Kind.ERROR) {
                    errors.add(d.getMessage(Locale.ROOT));
                } else if (d.getKind() == Diagnostic.Kind.WARNING || d.getKind() == Diagnostic.Kind.MANDATORY_WARNING) {
                    warnings.add(d.getMessage(Locale.ROOT));
                }
            }
            if (!ok && errors.isEmpty() && !compilerOut.toString().isBlank()) {
                errors.add(compilerOut.toString());
            }
            return new CompileResult(ok, errors, warnings, outDir, genDir);
        }
    }

    private static List<String> adaptOptions(CompilerBackend backend, List<String> extraOptions) {
        if (backend == CompilerBackend.JAVAC) {
            return extraOptions;
        }
        List<String> adapted = new ArrayList<>();
        boolean hasRelease = false;
        for (int i = 0; i < extraOptions.size(); i++) {
            String opt = extraOptions.get(i);
            if ("--release".equals(opt) && i + 1 < extraOptions.size()) {
                hasRelease = true;
                adapted.add("--release");
                adapted.add(extraOptions.get(++i));
            } else if (opt.startsWith("-Xlint") || "-Werror".equals(opt)) {
                // Skip javac-specific lint flags unsupported by EclipseCompiler.
            } else {
                adapted.add(opt);
            }
        }
        if (!hasRelease) {
            adapted.add("--release");
            adapted.add(String.valueOf(Runtime.version().feature()));
        }
        return adapted;
    }
}
