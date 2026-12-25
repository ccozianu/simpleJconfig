package me.mywiki.configurator.processor;

import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.Filer;
import javax.annotation.processing.Messager;
import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.ModuleElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.tools.Diagnostic;
import javax.tools.JavaFileObject;

import me.mywiki.configurator.InstanceMethod;
import me.mywiki.configurator.PostBuild;
import me.mywiki.configurator.SimpleConfig;
import me.mywiki.configurator.SimpleRecord;

/**
 * Unified JSR 269 annotation processor for {@link SimpleConfig} and {@link SimpleRecord}.
 *
 * <p>Groups all annotated interfaces belonging to the same top-level compilation unit {@code Foo.java}
 * into a single owned shadow compilation unit {@code SjcFoo.java} in the same package, mirroring
 * nested enclosing types as {@code Sjc<Enclosing>} static container classes and nesting each
 * generated {@code Builder} inside its generated class ({@code <Name>.Builder}).
 */
@SupportedAnnotationTypes({
    "me.mywiki.configurator.SimpleConfig",
    "me.mywiki.configurator.SimpleRecord"
})
public final class SimpleJConfigProcessor extends AbstractProcessor {

    static final String GENERATED_MARKER_FIELD = "__SJC_GENERATED";

    private Elements elements;
    private Filer filer;
    private Messager messager;
    private SourceVersion targetVersion;
    private boolean isEcj;
    private ProcessorSupport support;
    private ModelExtractor configExtractor;
    private RecordModelExtractor recordExtractor;

    private final Set<String> deferredTopLevels = new LinkedHashSet<>();
    private final Set<String> emittedShadowRoots = new LinkedHashSet<>();
    private final List<ProcessorSupport.PendingEcjHookCheck> pendingEcjHookChecks = new ArrayList<>();

    @Override
    public synchronized void init(ProcessingEnvironment processingEnv) {
        super.init(processingEnv);
        this.elements = processingEnv.getElementUtils();
        this.filer = processingEnv.getFiler();
        this.messager = processingEnv.getMessager();
        this.targetVersion = processingEnv.getSourceVersion();
        this.isEcj = processingEnv.getClass().getName().startsWith("org.eclipse.");
        this.support = new ProcessorSupport(this.elements, processingEnv.getTypeUtils(), this.messager);
        this.configExtractor = new ModelExtractor(this.support);
        this.recordExtractor = new RecordModelExtractor(this.support);
    }

    @Override
    public SourceVersion getSupportedSourceVersion() {
        return SourceVersion.latestSupported();
    }

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
        boolean finalRound = roundEnv.processingOver();

        if (!pendingEcjHookChecks.isEmpty()) {
            verifyPendingEcjHooks();
        }

        Map<TypeElement, List<ExecutableElement>> roundPostBuildIndex = new LinkedHashMap<>();
        Map<TypeElement, List<ExecutableElement>> roundInstanceMethodIndex = new LinkedHashMap<>();
        if (!finalRound) {
            for (Element pb : roundEnv.getElementsAnnotatedWith(PostBuild.class)) {
                if (pb instanceof ExecutableElement method && pb.getEnclosingElement() instanceof TypeElement owner) {
                    roundPostBuildIndex.computeIfAbsent(owner, k -> new ArrayList<>()).add(method);
                }
            }
            for (Element im : roundEnv.getElementsAnnotatedWith(InstanceMethod.class)) {
                if (im instanceof ExecutableElement method && im.getEnclosingElement() instanceof TypeElement owner) {
                    roundInstanceMethodIndex.computeIfAbsent(owner, k -> new ArrayList<>()).add(method);
                }
            }
        }

        Set<TypeElement> discovered = new LinkedHashSet<>();

        if (!deferredTopLevels.isEmpty()) {
            List<String> prevDeferred = new ArrayList<>(deferredTopLevels);
            deferredTopLevels.clear();
            for (String topFqcn : prevDeferred) {
                TypeElement topTe = elements.getTypeElement(topFqcn);
                if (topTe != null) {
                    collectAnnotatedInTree(topTe, discovered);
                }
            }
        }

        if (!finalRound) {
            collectRoundTargets(roundEnv, SimpleConfig.class, "@SimpleConfig", discovered);
            collectRoundTargets(roundEnv, SimpleRecord.class, "@SimpleRecord", discovered);
        }

        if (discovered.isEmpty()) {
            return !finalRound;
        }

        // Expand every discovered target's top-level unit so partial discovery never truncates sibling types.
        Set<TypeElement> expandedCandidates = new LinkedHashSet<>();
        Set<TypeElement> scannedRoots = new LinkedHashSet<>();
        for (TypeElement item : discovered) {
            Element root = item;
            while (root.getEnclosingElement() != null && root.getEnclosingElement().getKind() != ElementKind.PACKAGE) {
                root = root.getEnclosingElement();
            }
            if (root instanceof TypeElement topRoot && scannedRoots.add(topRoot)) {
                collectAnnotatedInTree(topRoot, expandedCandidates);
            }
            expandedCandidates.add(item);
        }

        // Group candidates by their top-level compilation unit TypeElement.
        Map<TypeElement, List<TargetEntry>> byTopLevel = new LinkedHashMap<>();
        for (TypeElement candidate : expandedCandidates) {
            boolean hasConfig = support.findAnnotation(candidate, ModelExtractor.SIMPLE_CONFIG_FQCN) != null;
            boolean hasRecord = support.findAnnotation(candidate, RecordModelExtractor.SIMPLE_RECORD_FQCN) != null;
            if (hasConfig && hasRecord) {
                support.error(candidate, "Interface '" + candidate.getSimpleName()
                        + "' cannot be annotated with both @SimpleConfig and @SimpleRecord");
                continue;
            }
            if (!hasConfig && !hasRecord) {
                continue;
            }
            ProcessorSupport.ShadowPlacement placement = support.computeShadowPlacement(candidate);
            if (placement == null) {
                continue;
            }
            if (emittedShadowRoots.contains(placement.shadowRootFqcn())) {
                continue;
            }
            byTopLevel.computeIfAbsent(placement.topLevel(), k -> new ArrayList<>())
                    .add(new TargetEntry(candidate, hasRecord, placement));
        }

        for (Map.Entry<TypeElement, List<TargetEntry>> unitEntry : byTopLevel.entrySet()) {
            processTopLevelUnit(
                    unitEntry.getKey(),
                    unitEntry.getValue(),
                    roundPostBuildIndex,
                    roundInstanceMethodIndex,
                    finalRound);
        }

        return !finalRound;
    }

    private void processTopLevelUnit(
            TypeElement topLevel,
            List<TargetEntry> entries,
            Map<TypeElement, List<ExecutableElement>> roundPostBuildIndex,
            Map<TypeElement, List<ExecutableElement>> roundInstanceMethodIndex,
            boolean finalRound) {
        ProcessorSupport.ShadowPlacement rootPlacement = entries.get(0).placement();
        String shadowRootFqcn = rootPlacement.shadowRootFqcn();

        TypeElement existingShadow = elements.getTypeElement(shadowRootFqcn);
        if (existingShadow != null && !isGeneratedShadowType(existingShadow)) {
            support.error(topLevel, "Cannot generate shadow namespace '" + shadowRootFqcn
                    + "' because a user-defined type with that name already exists");
            return;
        }

        // Pass 1: Pre-populate intra-unit sibling symbols so sibling generated types resolve in Round 1.
        ProcessorSupport.IntraUnitSymbols intraSymbols = support.createIntraUnitSymbols(rootPlacement.packageName());
        for (TargetEntry entry : entries) {
            String peekedName = entry.isRecord()
                    ? recordExtractor.peekGeneratedSimpleName(entry.element())
                    : configExtractor.peekGeneratedSimpleName(entry.element());
            if (peekedName != null) {
                String fqcn = entry.placement().containerQualifiedName() + "." + peekedName;
                intraSymbols.register(peekedName, fqcn, entry.element().getTypeParameters().size());
            }
        }

        // Pass 2: Extract & validate all models in this compilation unit.
        boolean anyError = false;
        boolean anyDeferred = false;
        List<ProcessorSupport.PendingEcjHookCheck> unitEcjChecks = new ArrayList<>();
        List<ExtractedMember> extracted = new ArrayList<>(entries.size());

        for (TargetEntry entry : entries) {
            if (entry.isRecord()) {
                RecordModelExtractor.ExtractionResult res = recordExtractor.extract(
                        entry.element(),
                        entry.placement(),
                        intraSymbols,
                        roundPostBuildIndex,
                        roundInstanceMethodIndex,
                        isEcj,
                        unitEcjChecks,
                        finalRound);
                switch (res.status()) {
                    case OK -> extracted.add(new ExtractedMember(
                            entry, res.model().recordSimpleName, null, res.model()));
                    case DEFERRED -> anyDeferred = true;
                    case ERROR -> anyError = true;
                }
            } else {
                ModelExtractor.ExtractionResult res = configExtractor.extract(
                        entry.element(),
                        entry.placement(),
                        intraSymbols,
                        roundPostBuildIndex,
                        roundInstanceMethodIndex,
                        isEcj,
                        unitEcjChecks,
                        finalRound);
                switch (res.status()) {
                    case OK -> extracted.add(new ExtractedMember(
                            entry, res.model().implSimpleName, res.model(), null));
                    case DEFERRED -> anyDeferred = true;
                    case ERROR -> anyError = true;
                }
            }
        }

        if (anyError) {
            return;
        }
        if (anyDeferred) {
            deferredTopLevels.add(topLevel.getQualifiedName().toString());
            return;
        }

        // Pass 3: Assemble the shadow container tree and check for sibling member-name collisions.
        ShadowContainerNode rootNode = new ShadowContainerNode(
                rootPlacement.shadowRootSimpleName(), rootPlacement.shadowRootPublic(), topLevel);
        if (!populateShadowTree(rootNode, extracted)) {
            return;
        }

        pendingEcjHookChecks.addAll(unitEcjChecks);

        // Pass 4: Emit Sjc<TopLevel>.java once with all originating elements.
        Set<Element> originating = new LinkedHashSet<>();
        originating.add(topLevel);
        for (ExtractedMember m : extracted) {
            originating.add(m.entry().element());
            if (m.configModel() != null && m.configModel().pairedBuilderElement != null) {
                originating.add(m.configModel().pairedBuilderElement);
            }
        }

        boolean emitGeneratedAnn = isGeneratedAnnotationVisible(topLevel);
        String source = emitShadowCompilationUnit(rootPlacement.packageName(), rootNode, emitGeneratedAnn);
        try {
            JavaFileObject file = filer.createSourceFile(shadowRootFqcn, originating.toArray(Element[]::new));
            try (Writer writer = file.openWriter()) {
                writer.write(source);
            }
            emittedShadowRoots.add(shadowRootFqcn);
        } catch (IOException e) {
            messager.printMessage(
                    Diagnostic.Kind.ERROR,
                    "Failed to generate " + shadowRootFqcn + ": " + e.getMessage(),
                    topLevel);
        }
    }

    private boolean isGeneratedAnnotationVisible(TypeElement topLevel) {
        if (targetVersion == null || targetVersion.compareTo(SourceVersion.RELEASE_9) < 0) {
            return false;
        }
        ModuleElement mod = elements.getModuleOf(topLevel);
        if (mod == null) {
            return elements.getTypeElement("javax.annotation.processing.Generated") != null;
        }
        return elements.getTypeElement(mod, "javax.annotation.processing.Generated") != null;
    }

    private boolean populateShadowTree(ShadowContainerNode rootNode, List<ExtractedMember> members) {
        boolean ok = true;
        for (ExtractedMember member : members) {
            ShadowContainerNode current = rootNode;
            boolean pathValid = true;
            for (ProcessorSupport.ShadowContainer step : member.entry().placement().intermediateContainers()) {
                ExtractedMember conflictingLeaf = current.leafByName.get(step.simpleName());
                if (conflictingLeaf != null) {
                    support.error(conflictingLeaf.entry().element(),
                            "Generated class name '" + step.simpleName() + "' inside '" + current.simpleName
                                    + "' collides with nested shadow container '" + step.simpleName() + "'");
                    support.error(member.entry().element(),
                            "Nested shadow container '" + step.simpleName() + "' inside '" + current.simpleName
                                    + "' collides with generated class from '"
                                    + conflictingLeaf.entry().element().getQualifiedName() + "'");
                    ok = false;
                    pathValid = false;
                    break;
                }
                current = current.childContainers.computeIfAbsent(
                        step.simpleName(),
                        k -> new ShadowContainerNode(step.simpleName(), step.isPublic(), member.entry().element()));
            }
            if (!pathValid) {
                continue;
            }
            String leafName = member.generatedSimpleName();
            ShadowContainerNode conflictingContainer = current.childContainers.get(leafName);
            if (conflictingContainer != null) {
                support.error(conflictingContainer.firstMemberElement,
                        "Nested shadow container '" + leafName + "' inside '" + current.simpleName
                                + "' collides with generated class from '"
                                + member.entry().element().getQualifiedName() + "'");
                support.error(member.entry().element(),
                        "Generated class name '" + leafName + "' inside '" + current.simpleName
                                + "' collides with nested shadow container '" + leafName + "'");
                ok = false;
                continue;
            }
            ExtractedMember existingLeaf = current.leafByName.putIfAbsent(leafName, member);
            if (existingLeaf != null) {
                support.error(existingLeaf.entry().element(),
                        "Duplicate generated class name '" + leafName + "' inside '" + current.simpleName
                                + "' (collides with '" + member.entry().element().getQualifiedName() + "')");
                support.error(member.entry().element(),
                        "Duplicate generated class name '" + leafName + "' inside '" + current.simpleName
                                + "' (collides with '" + existingLeaf.entry().element().getQualifiedName() + "')");
                ok = false;
            }
        }
        return ok;
    }

    private String emitShadowCompilationUnit(
            String packageName,
            ShadowContainerNode rootNode,
            boolean emitGeneratedAnn) {
        StringBuilder sb = new StringBuilder();
        if (!packageName.isEmpty()) {
            sb.append("package ").append(packageName).append(";\n\n");
        }
        if (emitGeneratedAnn) {
            sb.append("@javax.annotation.processing.Generated(\"")
                    .append(SimpleJConfigProcessor.class.getCanonicalName()).append("\")\n");
        } else {
            sb.append("/* Generated by ").append(SimpleJConfigProcessor.class.getCanonicalName()).append(" */\n");
        }
        String vis = rootNode.isPublic ? "public " : "";
        sb.append(vis).append("final class ").append(rootNode.simpleName).append(" {\n\n");
        sb.append("    private static final boolean ").append(GENERATED_MARKER_FIELD).append(" = true;\n\n");
        sb.append("    private ").append(rootNode.simpleName).append("() {\n");
        sb.append("    }\n");

        emitContainerMembers(sb, rootNode, "    ");

        sb.append("}\n");
        return sb.toString();
    }

    private static void emitContainerMembers(StringBuilder sb, ShadowContainerNode node, String indent) {
        for (ExtractedMember leaf : node.leafByName.values()) {
            sb.append("\n");
            if (leaf.recordModel() != null) {
                RecordSourceEmitter.emitRecordMemberClass(sb, leaf.recordModel(), indent);
            } else {
                SourceEmitter.emitConfigMemberClass(sb, leaf.configModel(), indent);
            }
        }
        for (ShadowContainerNode child : node.childContainers.values()) {
            sb.append("\n");
            String vis = child.isPublic ? "public " : "";
            sb.append(indent).append(vis).append("static final class ").append(child.simpleName).append(" {\n\n");
            sb.append(indent).append("    private ").append(child.simpleName).append("() {\n");
            sb.append(indent).append("    }\n");
            emitContainerMembers(sb, child, indent + "    ");
            sb.append(indent).append("}\n");
        }
    }

    private void verifyPendingEcjHooks() {
        List<ProcessorSupport.PendingEcjHookCheck> checks = new ArrayList<>(pendingEcjHookChecks);
        pendingEcjHookChecks.clear();
        for (ProcessorSupport.PendingEcjHookCheck check : checks) {
            TypeElement iface = elements.getTypeElement(check.ifaceFqcn());
            if (iface == null) {
                continue;
            }
            for (Element enclosed : iface.getEnclosedElements()) {
                if (enclosed.getKind() == ElementKind.METHOD) {
                    ExecutableElement m = (ExecutableElement) enclosed;
                    if (m.getModifiers().contains(Modifier.STATIC)
                            && m.getSimpleName().contentEquals(check.methodName())
                            && support.findAnnotation(m, ProcessorSupport.POST_BUILD_FQCN) != null) {
                        if (m.getParameters().size() != 1) {
                            support.error(m, "Static @PostBuild method '" + check.methodName()
                                    + "' must take 1 parameter of type " + check.expectedBuilderDisplay());
                        } else {
                            TypeMirror pt = m.getParameters().get(0).asType();
                            if (!support.matchesGeneratedBuilderType(
                                    pt,
                                    check.fullBuilderFqcn(),
                                    check.generatedSimpleName(),
                                    check.builderSimpleName(),
                                    iface,
                                    m,
                                    check.typeParams())) {
                                support.error(m, "Static @PostBuild method '" + check.methodName()
                                        + "' parameter must be " + check.expectedBuilderDisplay()
                                        + " (acts on the partially constructed builder, not the constructed object), got "
                                        + ProcessorSupport.formatType(pt));
                            }
                        }
                    }
                }
            }
        }
    }

    private void collectRoundTargets(
            RoundEnvironment roundEnv,
            Class<? extends java.lang.annotation.Annotation> annClass,
            String annDisplay,
            Set<TypeElement> out) {
        for (Element annotated : roundEnv.getElementsAnnotatedWith(annClass)) {
            if (!(annotated instanceof TypeElement te)) {
                messager.printMessage(Diagnostic.Kind.ERROR, annDisplay + " can only be applied to interfaces", annotated);
                continue;
            }
            out.add(te);
        }
    }

    private void collectAnnotatedInTree(Element element, Set<TypeElement> out) {
        if (element instanceof TypeElement te) {
            if (support.findAnnotation(te, ModelExtractor.SIMPLE_CONFIG_FQCN) != null
                    || support.findAnnotation(te, RecordModelExtractor.SIMPLE_RECORD_FQCN) != null) {
                out.add(te);
            }
        }
        for (Element child : element.getEnclosedElements()) {
            if (child instanceof TypeElement) {
                collectAnnotatedInTree(child, out);
            }
        }
    }

    private static boolean isGeneratedShadowType(TypeElement existingShadow) {
        for (Element enclosed : existingShadow.getEnclosedElements()) {
            if (enclosed.getKind() == ElementKind.FIELD
                    && enclosed.getSimpleName().contentEquals(GENERATED_MARKER_FIELD)) {
                Set<Modifier> mods = enclosed.getModifiers();
                if (mods.contains(Modifier.PRIVATE)
                        && mods.contains(Modifier.STATIC)
                        && mods.contains(Modifier.FINAL)
                        && enclosed.asType().getKind() == TypeKind.BOOLEAN) {
                    return true;
                }
            }
        }
        return false;
    }

    private record TargetEntry(
            TypeElement element,
            boolean isRecord,
            ProcessorSupport.ShadowPlacement placement) {
    }

    private record ExtractedMember(
            TargetEntry entry,
            String generatedSimpleName,
            ConfigModel configModel,
            RecordModel recordModel) {
    }

    private static final class ShadowContainerNode {
        final String simpleName;
        final boolean isPublic;
        final Element firstMemberElement;
        final Map<String, ExtractedMember> leafByName = new LinkedHashMap<>();
        final Map<String, ShadowContainerNode> childContainers = new LinkedHashMap<>();

        ShadowContainerNode(String simpleName, boolean isPublic, Element firstMemberElement) {
            this.simpleName = simpleName;
            this.isPublic = isPublic;
            this.firstMemberElement = firstMemberElement;
        }
    }
}
