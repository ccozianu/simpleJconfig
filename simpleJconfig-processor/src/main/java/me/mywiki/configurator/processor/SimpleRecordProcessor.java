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

import me.mywiki.configurator.SimpleRecord;

/**
 * JSR 269 annotation processor for {@link SimpleRecord} with multi-round deferral support.
 */
@SupportedAnnotationTypes("me.mywiki.configurator.SimpleRecord")
public final class SimpleRecordProcessor extends AbstractProcessor {

    private Elements elements;
    private Filer filer;
    private Messager messager;
    private SourceVersion targetVersion;
    private RecordModelExtractor extractor;
    private final Set<String> deferredElements = new LinkedHashSet<>();

    @Override
    public synchronized void init(ProcessingEnvironment processingEnv) {
        super.init(processingEnv);
        this.elements = processingEnv.getElementUtils();
        this.filer = processingEnv.getFiler();
        this.messager = processingEnv.getMessager();
        this.targetVersion = processingEnv.getSourceVersion();
        this.extractor = new RecordModelExtractor(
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
            for (Element annotated : roundEnv.getElementsAnnotatedWith(SimpleRecord.class)) {
                if (!(annotated instanceof TypeElement typeElement)) {
                    messager.printMessage(Diagnostic.Kind.ERROR, "@SimpleRecord can only be applied to interfaces", annotated);
                    continue;
                }
                toProcess.add(typeElement);
            }
        }

        for (TypeElement typeElement : toProcess) {
            RecordModelExtractor.ExtractionResult result = extractor.extract(typeElement, finalRound);
            switch (result.status()) {
                case OK -> generateFiles(result.model());
                case DEFERRED -> deferredElements.add(typeElement.getQualifiedName().toString());
                case ERROR -> {
                    // Diagnostic already reported by RecordModelExtractor.
                }
            }
        }

        return !finalRound;
    }

    private void generateFiles(RecordModel model) {
        Element[] origin = new Element[] {model.roElement};
        String builderFqcn = qualify(model.packageName, model.builderSimpleName);
        writeSource(builderFqcn, RecordSourceEmitter.emitBuilder(model, targetVersion), model.roElement, origin);

        String recordFqcn = qualify(model.packageName, model.recordSimpleName);
        writeSource(recordFqcn, RecordSourceEmitter.emitRecord(model, targetVersion), model.roElement, origin);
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
