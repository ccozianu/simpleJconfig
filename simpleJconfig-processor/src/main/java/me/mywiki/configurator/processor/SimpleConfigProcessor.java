package me.mywiki.configurator.processor;

import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.Filer;
import javax.annotation.processing.Messager;
import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import javax.lang.model.util.Elements;
import javax.tools.Diagnostic;
import javax.tools.JavaFileObject;

import me.mywiki.configurator.SimpleConfig;

/**
 * JSR 269 annotation processor for {@link SimpleConfig} with multi-round deferral support.
 */
@SupportedAnnotationTypes("me.mywiki.configurator.SimpleConfig")
public final class SimpleConfigProcessor extends AbstractProcessor {

    private Elements elements;
    private Filer filer;
    private Messager messager;
    private SourceVersion targetVersion;
    private ModelExtractor extractor;
    private final Set<String> deferredElements = new LinkedHashSet<>();

    @Override
    public synchronized void init(ProcessingEnvironment processingEnv) {
        super.init(processingEnv);
        this.elements = processingEnv.getElementUtils();
        this.filer = processingEnv.getFiler();
        this.messager = processingEnv.getMessager();
        this.targetVersion = processingEnv.getSourceVersion();
        this.extractor = new ModelExtractor(
                this.elements,
                processingEnv.getTypeUtils(),
                this.messager);
    }

    @Override
    public SourceVersion getSupportedSourceVersion() {
        return SourceVersion.latestSupported();
    }

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
        boolean finalRound = roundEnv.processingOver();
        List<TypeElement> toProcess = new ArrayList<>();

        // Re-resolve any elements deferred from earlier rounds.
        if (!deferredElements.isEmpty()) {
            List<String> prevDeferred = new ArrayList<>(deferredElements);
            deferredElements.clear();
            for (String fqcn : prevDeferred) {
                TypeElement te = elements.getTypeElement(fqcn);
                if (te != null) {
                    toProcess.add(te);
                }
            }
        }

        if (!finalRound) {
            for (Element annotated : roundEnv.getElementsAnnotatedWith(SimpleConfig.class)) {
                if (!(annotated instanceof TypeElement typeElement)) {
                    messager.printMessage(Diagnostic.Kind.ERROR, "@SimpleConfig can only be applied to interfaces", annotated);
                    continue;
                }
                toProcess.add(typeElement);
            }
        }

        for (TypeElement typeElement : toProcess) {
            ModelExtractor.ExtractionResult result = extractor.extract(typeElement, finalRound);
            switch (result.status()) {
                case OK -> generateFiles(result.model());
                case DEFERRED -> deferredElements.add(typeElement.getQualifiedName().toString());
                case ERROR -> {
                    // Diagnostic already reported by ModelExtractor.
                }
            }
        }

        return !finalRound;
    }

    private void generateFiles(ConfigModel model) {
        List<Element> originating = new ArrayList<>();
        originating.add(model.configElement);
        if (model.pairedBuilderElement != null) {
            originating.add(model.pairedBuilderElement);
        }
        Element[] originArray = originating.toArray(Element[]::new);

        if (!model.pairedMode) {
            String builderFqcn = qualify(model.packageName, model.builderSimpleName);
            writeSource(builderFqcn, SourceEmitter.emitStandaloneBuilder(model, targetVersion), model.configElement, originArray);
        }
        String implFqcn = qualify(model.packageName, model.implSimpleName);
        writeSource(implFqcn, SourceEmitter.emitConfigImpl(model, targetVersion), model.configElement, originArray);
    }

    private void writeSource(String fqcn, String source, Element reportElement, Element[] originatingElements) {
        try {
            JavaFileObject file = filer.createSourceFile(fqcn, originatingElements);
            try (Writer writer = file.openWriter()) {
                writer.write(source);
            }
        } catch (IOException e) {
            messager.printMessage(
                    Diagnostic.Kind.ERROR,
                    "Failed to generate " + fqcn + ": " + e.getMessage(),
                    reportElement);
        }
    }

    private static String qualify(String pkg, String simpleName) {
        return pkg.isEmpty() ? simpleName : pkg + "." + simpleName;
    }
}
