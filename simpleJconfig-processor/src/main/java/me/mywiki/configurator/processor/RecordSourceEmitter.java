package me.mywiki.configurator.processor;

import java.util.ArrayList;
import java.util.List;
import javax.lang.model.SourceVersion;
import javax.lang.model.type.TypeKind;

/**
 * Generates clean, zero-reflection, JDK 8+ compatible Java source files for validated {@link RecordModel} instances:
 * <ul>
 *   <li>{@code <Name>Builder.java} — fluent keyword builder with getters, {@code is<Prop>Set()} checks,
 *       staged initialization (defaults -&gt; {@code @PostBuild} builder hooks -&gt; completeness/non-null
 *       validation), {@code done()}, {@code doneFrozen()}, and {@code from(RO)}</li>
 *   <li>{@code <Name>.java} — mutable record class with public fields, getters, JavaBean setters,
 *       validated default &amp; copy constructors, {@code cloneBuilder()}, {@code freeze()},
 *       fail-fast {@code hashCode()}, and nested immutable {@code _Frozen} snapshot</li>
 * </ul>
 */
final class RecordSourceEmitter {

    private static final String GENERATOR_NAME = SimpleRecordProcessor.class.getCanonicalName();

    private RecordSourceEmitter() {
    }

    static String emitBuilder(RecordModel model, SourceVersion targetVersion) {
        StringBuilder sb = new StringBuilder();
        String vis = model.isPublic ? "public " : "";
        String tpDecl = model.typeParamDeclarations();
        String tpArgs = model.typeParamArgs();
        String diamond = model.typeParams.isEmpty() ? "" : "<>";
        String builderSelf = model.builderTypeRef();
        String recordRef = model.recordTypeRef();
        String roRef = model.roTypeRef();

        List<RecordModel.PropertyModel> defaultMethodProps = new ArrayList<>();
        for (RecordModel.PropertyModel p : model.properties) {
            if (p.defaultKind() == ConfigModel.DefaultKind.DEFAULT_METHOD) {
                defaultMethodProps.add(p);
            }
        }
        List<RecordModel.PostBuildHook> builderHooks = new ArrayList<>();
        for (RecordModel.PostBuildHook h : model.postBuildHooks) {
            if (h.isBuilderHook()) {
                builderHooks.add(h);
            }
        }

        emitPackageAndHeader(sb, model.packageName, targetVersion);
        sb.append(vis).append("final class ").append(model.builderSimpleName).append(tpDecl).append(" {\n\n");

        emitTransformerConstants(sb, model, "    ");

        for (RecordModel.PropertyModel p : model.properties) {
            sb.append("    ").append(p.typeSource()).append(" _f_").append(p.name()).append(";\n");
            sb.append("    boolean _s_").append(p.name()).append(";\n");
        }
        if (!model.properties.isEmpty()) {
            sb.append("\n");
        }

        // Constructors
        sb.append("    private ").append(model.builderSimpleName).append("() {\n");
        sb.append("    }\n\n");

        sb.append("    private ").append(model.builderSimpleName).append("(").append(builderSelf).append(" _copy) {\n");
        for (RecordModel.PropertyModel p : model.properties) {
            sb.append("        this._f_").append(p.name()).append(" = _copy._f_").append(p.name()).append(";\n");
            sb.append("        this._s_").append(p.name()).append(" = _copy._s_").append(p.name()).append(";\n");
        }
        sb.append("    }\n\n");

        sb.append("    private ").append(model.builderSimpleName).append("(").append(roRef).append(" _src) {\n");
        sb.append("        java.util.Objects.requireNonNull(_src, \"source must not be null\");\n");
        for (RecordModel.PropertyModel p : model.properties) {
            sb.append("        this._f_").append(p.name()).append(" = _src.").append(p.name()).append("();\n");
            sb.append("        this._s_").append(p.name()).append(" = true;\n");
        }
        sb.append("    }\n\n");

        // Static factories
        String staticTp = tpDecl.isEmpty() ? "" : tpDecl + " ";
        boolean hasCreateProp = hasProperty(model, "create");
        boolean hasBuilderProp = hasProperty(model, "builder");

        sb.append("    static ").append(staticTp).append(builderSelf).append(" __create() {\n");
        sb.append("        return new ").append(model.builderSimpleName).append(diamond).append("();\n");
        sb.append("    }\n\n");

        sb.append("    static ").append(staticTp).append(builderSelf).append(" _prepareDefault() {\n");
        sb.append("        ").append(builderSelf).append(" _work = new ").append(model.builderSimpleName).append(diamond).append("();\n");
        sb.append("        _work._prepareForBuild();\n");
        sb.append("        return _work;\n");
        sb.append("    }\n\n");

        if (!hasCreateProp) {
            sb.append("    public static ").append(staticTp).append(builderSelf).append(" create() {\n");
            sb.append("        return new ").append(model.builderSimpleName).append(diamond).append("();\n");
            sb.append("    }\n\n");
        }

        if (!hasBuilderProp) {
            sb.append("    public static ").append(staticTp).append(builderSelf).append(" builder() {\n");
            sb.append("        return new ").append(model.builderSimpleName).append(diamond).append("();\n");
            sb.append("    }\n\n");
        }

        sb.append("    public static ").append(staticTp).append(builderSelf).append(" __from(").append(roRef).append(" _src) {\n");
        sb.append("        return new ").append(model.builderSimpleName).append(diamond).append("(_src);\n");
        sb.append("    }\n\n");

        if (!model.hasFromCollisionOnBuilder) {
            sb.append("    public static ").append(staticTp).append(builderSelf).append(" from(").append(roRef).append(" _src) {\n");
            sb.append("        return new ").append(model.builderSimpleName).append(diamond).append("(_src);\n");
            sb.append("    }\n\n");
        }

        // Fluent keyword setters, getters, and is<Prop>Set() checks
        for (RecordModel.PropertyModel p : model.properties) {
            if (p.transformerNeedsCast()) {
                sb.append("    @SuppressWarnings(\"unchecked\")\n");
            }
            sb.append("    public ").append(builderSelf).append(" ").append(p.name())
                    .append("(").append(p.typeSource()).append(" _val) {\n");
            if (p.transformerQualifiedName() != null) {
                sb.append("        this._f_").append(p.name()).append(" = ");
                if (p.transformerNeedsCast()) {
                    sb.append("(").append(boxedTypeName(p)).append(") ");
                }
                sb.append("_T_").append(p.name()).append(".apply(_val);\n");
            } else {
                sb.append("        this._f_").append(p.name()).append(" = _val;\n");
            }
            sb.append("        this._s_").append(p.name()).append(" = true;\n");
            sb.append("        return this;\n");
            sb.append("    }\n\n");

            sb.append("    public ").append(p.typeSource()).append(" ").append(p.name()).append("() {\n");
            sb.append("        return this._f_").append(p.name()).append(";\n");
            sb.append("    }\n\n");

            if (!hasProperty(model, p.isSetName())) {
                sb.append("    public boolean ").append(p.isSetName()).append("() {\n");
                sb.append("        return this._s_").append(p.name()).append(";\n");
                sb.append("    }\n\n");
            }
        }

        // Staged initialization & validation on isolated working builder
        sb.append("    void _prepareForBuild() {\n");
        // Stage 1: Apply annotation defaults (@DefaultsTo*) to unset fields
        for (RecordModel.PropertyModel p : model.properties) {
            if (p.defaultKind() == ConfigModel.DefaultKind.STRING || p.defaultKind() == ConfigModel.DefaultKind.INTEGER) {
                sb.append("        if (!this._s_").append(p.name()).append(") {\n");
                sb.append("            this._f_").append(p.name()).append(" = ").append(p.defaultLiteral()).append(";\n");
                sb.append("            this._s_").append(p.name()).append(" = true;\n");
                sb.append("        }\n");
            } else if (p.defaultKind() == ConfigModel.DefaultKind.CLASS) {
                sb.append("        if (!this._s_").append(p.name()).append(") {\n");
                sb.append("            this._f_").append(p.name()).append(" = new ").append(p.defaultLiteral())
                        .append(p.defaultClassGeneric() ? "<>()" : "()").append(";\n");
                sb.append("            this._s_").append(p.name()).append(" = true;\n");
                sb.append("        }\n");
            }
        }
        // Stage 2: Apply Java default methods via cycle-safe, order-independent _DefaultResolver
        if (!defaultMethodProps.isEmpty()) {
            sb.append("        _DefaultResolver").append(tpArgs).append(" _res = new _DefaultResolver").append(diamond).append("(this);\n");
            for (RecordModel.PropertyModel p : defaultMethodProps) {
                sb.append("        ").append(p.typeSource()).append(" _d_").append(p.name())
                        .append(" = this._s_").append(p.name())
                        .append(" ? this._f_").append(p.name())
                        .append(" : _res.").append(p.name()).append("();\n");
            }
            for (RecordModel.PropertyModel p : defaultMethodProps) {
                sb.append("        if (!this._s_").append(p.name()).append(") {\n");
                sb.append("            this._f_").append(p.name()).append(" = _d_").append(p.name()).append(";\n");
                sb.append("            this._s_").append(p.name()).append(" = true;\n");
                sb.append("        }\n");
            }
        }
        // Stage 3: Execute static @PostBuild builder hooks after all defaults are populated
        for (RecordModel.PostBuildHook hook : builderHooks) {
            sb.append("        ").append(hook.declaringInterfaceQualifiedName())
                    .append('.').append(hook.methodName()).append("(this);\n");
        }
        // Stage 4: Verify all non-@Nullable fields are assigned (and non-null for reference types)
        List<RecordModel.PropertyModel> requiredProps = new ArrayList<>();
        for (RecordModel.PropertyModel p : model.properties) {
            if (!p.nullable()) {
                requiredProps.add(p);
            }
        }
        if (!requiredProps.isEmpty()) {
            sb.append("        java.util.List<String> _missing = null;\n");
            for (RecordModel.PropertyModel p : requiredProps) {
                sb.append("        if (!this._s_").append(p.name()).append(") {\n");
                sb.append("            if (_missing == null) {\n");
                sb.append("                _missing = new java.util.ArrayList<>();\n");
                sb.append("            }\n");
                sb.append("            _missing.add(\"").append(p.name()).append("\");\n");
                if (!p.typeKind().isPrimitive()) {
                    sb.append("        } else if (this._f_").append(p.name()).append(" == null) {\n");
                    sb.append("            if (_missing == null) {\n");
                    sb.append("                _missing = new java.util.ArrayList<>();\n");
                    sb.append("            }\n");
                    sb.append("            _missing.add(\"").append(p.name()).append(" (null)\");\n");
                }
                sb.append("        }\n");
            }
            sb.append("        if (_missing != null) {\n");
            sb.append("            throw new me.mywiki.configurator.ReflectiveConfigurator.MissingPropertyException(\n");
            sb.append("                    \"Record ").append(model.recordSimpleName)
                    .append(" missing required properties: \" + _missing);\n");
            sb.append("        }\n");
        }
        sb.append("    }\n\n");

        // done() -> validated mutable record (operating on isolated copy so builder stays reusable)
        sb.append("    public ").append(recordRef).append(" done() {\n");
        sb.append("        ").append(builderSelf).append(" _work = new ").append(model.builderSimpleName).append(diamond).append("(this);\n");
        sb.append("        _work._prepareForBuild();\n");
        sb.append("        return new ").append(model.recordSimpleName).append(diamond).append("(_work);\n");
        sb.append("    }\n\n");

        // doneFrozen() -> validated immutable RO snapshot
        sb.append("    public ").append(roRef).append(" doneFrozen() {\n");
        sb.append("        return done().freeze();\n");
        sb.append("    }\n");

        // Nested _DefaultResolver inside Builder (only emitted when default methods exist)
        if (!defaultMethodProps.isEmpty()) {
            emitDefaultResolver(sb, model, builderSelf);
        }

        sb.append("}\n");
        return sb.toString();
    }

    static String emitRecord(RecordModel model, SourceVersion targetVersion) {
        StringBuilder sb = new StringBuilder();
        String vis = model.isPublic ? "public " : "";
        String tpDecl = model.typeParamDeclarations();
        String tpArgs = model.typeParamArgs();
        String diamond = model.typeParams.isEmpty() ? "" : "<>";
        String roRef = model.roTypeRef();
        String recordRef = model.recordTypeRef();
        String builderRef = model.builderTypeRef();
        String builderWitness = tpArgs.isEmpty() ? "" : tpArgs;

        List<RecordModel.PostBuildHook> validationHooks = new ArrayList<>();
        for (RecordModel.PostBuildHook h : model.postBuildHooks) {
            if (!h.isBuilderHook()) {
                validationHooks.add(h);
            }
        }

        emitPackageAndHeader(sb, model.packageName, targetVersion);
        sb.append(vis).append("final class ").append(model.recordSimpleName).append(tpDecl)
                .append(" implements ").append(roRef).append(" {\n\n");

        emitTransformerConstants(sb, model, "    ");

        // Direct mutable fields (enabling e.g. cell.solvedDepsCount++)
        for (RecordModel.PropertyModel p : model.properties) {
            sb.append("    ").append(vis).append(p.typeSource()).append(" ").append(p.name()).append(";\n");
        }
        if (!model.properties.isEmpty()) {
            sb.append("\n");
        }

        // Static factory methods
        String staticTp = tpDecl.isEmpty() ? "" : tpDecl + " ";
        boolean hasBuilderProp = hasProperty(model, "builder");
        boolean hasCreateProp = hasProperty(model, "create");

        if (!hasBuilderProp) {
            sb.append("    public static ").append(staticTp).append(builderRef).append(" builder() {\n");
            sb.append("        return ").append(model.builderSimpleName).append(".").append(builderWitness).append("__create();\n");
            sb.append("    }\n\n");
        }

        if (!hasCreateProp) {
            sb.append("    public static ").append(staticTp).append(builderRef).append(" create() {\n");
            sb.append("        return ").append(model.builderSimpleName).append(".").append(builderWitness).append("__create();\n");
            sb.append("    }\n\n");
        }

        if (!model.hasFromCollisionOnRecord) {
            sb.append("    public static ").append(staticTp).append(builderRef).append(" from(").append(roRef).append(" _src) {\n");
            sb.append("        return ").append(model.builderSimpleName).append(".").append(builderWitness).append("__from(_src);\n");
            sb.append("    }\n\n");
        }

        if (!model.hasCopyOfCollision) {
            sb.append("    public static ").append(staticTp).append(recordRef).append(" copyOf(").append(roRef).append(" _src) {\n");
            sb.append("        return new ").append(model.recordSimpleName).append(diamond).append("(_src);\n");
            sb.append("    }\n\n");
        }

        if (!model.hasFreezeOfCollision) {
            sb.append("    public static ").append(staticTp).append(roRef).append(" freezeOf(").append(roRef).append(" _src) {\n");
            sb.append("        java.util.Objects.requireNonNull(_src, \"source must not be null\");\n");
            sb.append("        if (_src instanceof _Frozen) {\n");
            sb.append("            return _src;\n");
            sb.append("        }\n");
            sb.append("        return new _Frozen").append(diamond).append("(_src);\n");
            sb.append("    }\n\n");
        }

        // Default no-arg constructor: routes through the exact same validated builder pipeline
        sb.append("    ").append(vis).append(model.recordSimpleName).append("() {\n");
        sb.append("        this(").append(model.builderSimpleName).append(".").append(builderWitness).append("_prepareDefault());\n");
        sb.append("    }\n\n");

        // Copy constructor from any I<Name>RO (validates non-null for non-@Nullable reference properties)
        sb.append("    ").append(vis).append(model.recordSimpleName).append("(").append(roRef).append(" _src) {\n");
        sb.append("        java.util.Objects.requireNonNull(_src, \"source must not be null\");\n");
        for (RecordModel.PropertyModel p : model.properties) {
            if (!p.typeKind().isPrimitive() && !p.nullable()) {
                sb.append("        this.").append(p.name()).append(" = java.util.Objects.requireNonNull(_src.")
                        .append(p.name()).append("(), \"Property '").append(p.name()).append("' must not be null\");\n");
            } else {
                sb.append("        this.").append(p.name()).append(" = _src.").append(p.name()).append("();\n");
            }
        }
        if (!validationHooks.isEmpty()) {
            sb.append("        _runValidationHooks();\n");
        }
        sb.append("    }\n\n");

        // Package-private constructor from already-validated builder
        sb.append("    ").append(model.recordSimpleName).append("(").append(builderRef).append(" _b) {\n");
        for (RecordModel.PropertyModel p : model.properties) {
            sb.append("        this.").append(p.name()).append(" = _b._f_").append(p.name()).append(";\n");
        }
        if (!validationHooks.isEmpty()) {
            sb.append("        _runValidationHooks();\n");
        }
        sb.append("    }\n\n");

        if (!validationHooks.isEmpty()) {
            sb.append("    private void _runValidationHooks() {\n");
            for (RecordModel.PostBuildHook hook : validationHooks) {
                sb.append("        this.").append(hook.methodName()).append("();\n");
            }
            sb.append("    }\n\n");
        }

        // Record-style getters implementing I<Name>RO + JavaBean void setters
        for (RecordModel.PropertyModel p : model.properties) {
            sb.append("    @Override\n");
            sb.append("    public ").append(p.typeSource()).append(" ").append(p.name()).append("() {\n");
            sb.append("        return this.").append(p.name()).append(";\n");
            sb.append("    }\n\n");

            if (p.transformerNeedsCast()) {
                sb.append("    @SuppressWarnings(\"unchecked\")\n");
            }
            sb.append("    public void ").append(p.setterName())
                    .append("(").append(p.typeSource()).append(" _val) {\n");
            boolean enforceNonNull = !p.typeKind().isPrimitive() && !p.nullable();
            if (p.transformerQualifiedName() != null) {
                sb.append("        ").append(p.typeSource()).append(" _transformed = ");
                if (p.transformerNeedsCast()) {
                    sb.append("(").append(boxedTypeName(p)).append(") ");
                }
                sb.append("_T_").append(p.name()).append(".apply(_val);\n");
                if (enforceNonNull) {
                    sb.append("        this.").append(p.name()).append(" = java.util.Objects.requireNonNull(_transformed, \"Property '")
                            .append(p.name()).append("' must not be null\");\n");
                } else {
                    sb.append("        this.").append(p.name()).append(" = _transformed;\n");
                }
            } else {
                if (enforceNonNull) {
                    sb.append("        this.").append(p.name()).append(" = java.util.Objects.requireNonNull(_val, \"Property '")
                            .append(p.name()).append("' must not be null\");\n");
                } else {
                    sb.append("        this.").append(p.name()).append(" = _val;\n");
                }
            }
            sb.append("    }\n\n");
        }

        // cloneBuilder()
        if (model.declaresCloneBuilder) {
            sb.append("    @Override\n");
        }
        sb.append("    public ").append(builderRef).append(" cloneBuilder() {\n");
        sb.append("        return ").append(model.builderSimpleName).append(".").append(builderWitness).append("__from(this);\n");
        sb.append("    }\n\n");

        // freeze() -> detached immutable I<Name>RO snapshot
        if (model.declaresFreeze) {
            sb.append("    @Override\n");
        }
        sb.append("    public ").append(roRef).append(" freeze() {\n");
        sb.append("        return new _Frozen").append(diamond).append("(this);\n");
        sb.append("    }\n\n");

        // equals (symmetric across mutable Record and _Frozen)
        emitEquals(sb, model, "this.", "    ");

        // hashCode() fails fast on mutable instances!
        sb.append("    @Override\n");
        sb.append("    public int hashCode() {\n");
        sb.append("        throw new IllegalStateException(\"Cannot call hashCode() on mutable ")
                .append(model.recordSimpleName).append("; call freeze() first\");\n");
        sb.append("    }\n\n");

        // toString()
        emitToString(sb, model, model.recordSimpleName, "this.", "    ");

        // Nested immutable _Frozen snapshot
        emitFrozenClass(sb, model);

        sb.append("}\n");
        return sb.toString();
    }

    private static void emitFrozenClass(StringBuilder sb, RecordModel model) {
        String tpDecl = model.typeParamDeclarations();
        String tpArgs = model.typeParamArgs();
        String roRef = model.roTypeRef();
        String builderRef = model.builderTypeRef();
        String builderWitness = tpArgs.isEmpty() ? "" : tpArgs;

        boolean needsListHelper = false;
        boolean needsSetHelper = false;
        boolean needsMapHelper = false;
        for (RecordModel.PropertyModel p : model.properties) {
            switch (p.freezeCopyKind()) {
                case LIST -> needsListHelper = true;
                case SET -> needsSetHelper = true;
                case MAP -> needsMapHelper = true;
                default -> {
                }
            }
        }

        sb.append("\n");
        sb.append("    private static final class _Frozen").append(tpDecl)
                .append(" implements ").append(roRef).append(" {\n\n");

        for (RecordModel.PropertyModel p : model.properties) {
            sb.append("        private final ").append(p.typeSource()).append(" _f_").append(p.name()).append(";\n");
        }
        if (!model.properties.isEmpty()) {
            sb.append("\n");
        }

        sb.append("        _Frozen(").append(roRef).append(" _src) {\n");
        for (RecordModel.PropertyModel p : model.properties) {
            String srcRead = "_src." + p.name() + "()";
            String frozenExpr = switch (p.freezeCopyKind()) {
                case LIST -> "_freezeList(" + srcRead + ")";
                case SET -> "_freezeSet(" + srcRead + ")";
                case MAP -> "_freezeMap(" + srcRead + ")";
                case PRIMITIVE_ARRAY -> "(" + srcRead + " == null ? null : " + srcRead + ".clone())";
                case NONE -> srcRead;
            };
            sb.append("            this._f_").append(p.name()).append(" = ").append(frozenExpr).append(";\n");
        }
        sb.append("        }\n\n");

        for (RecordModel.PropertyModel p : model.properties) {
            sb.append("        @Override\n");
            sb.append("        public ").append(p.typeSource()).append(" ").append(p.name()).append("() {\n");
            sb.append("            return this._f_").append(p.name()).append(";\n");
            sb.append("        }\n\n");
        }

        if (model.declaresCloneBuilder) {
            sb.append("        @Override\n");
            sb.append("        public ").append(builderRef).append(" cloneBuilder() {\n");
            sb.append("            return ").append(model.builderSimpleName).append(".").append(builderWitness).append("__from(this);\n");
            sb.append("        }\n\n");
        }

        if (model.declaresFreeze) {
            sb.append("        @Override\n");
            sb.append("        public ").append(roRef).append(" freeze() {\n");
            sb.append("            return this;\n");
            sb.append("        }\n\n");
        }

        emitEquals(sb, model, "this._f_", "        ");
        emitFrozenHashCode(sb, model, "        ");
        emitToString(sb, model, model.recordSimpleName + "[frozen]", "this._f_", "        ");

        if (needsListHelper) {
            sb.append("\n");
            sb.append("        private static <E> java.util.List<E> _freezeList(java.util.List<E> _l) {\n");
            sb.append("            return _l == null ? null : java.util.Collections.unmodifiableList(new java.util.ArrayList<E>(_l));\n");
            sb.append("        }\n");
        }
        if (needsSetHelper) {
            sb.append("\n");
            sb.append("        private static <E> java.util.Set<E> _freezeSet(java.util.Set<E> _s) {\n");
            sb.append("            return _s == null ? null : java.util.Collections.unmodifiableSet(new java.util.LinkedHashSet<E>(_s));\n");
            sb.append("        }\n");
        }
        if (needsMapHelper) {
            sb.append("\n");
            sb.append("        private static <K, V> java.util.Map<K, V> _freezeMap(java.util.Map<K, V> _m) {\n");
            sb.append("            return _m == null ? null : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<K, V>(_m));\n");
            sb.append("        }\n");
        }

        sb.append("    }\n");
    }

    private static void emitDefaultResolver(StringBuilder sb, RecordModel model, String builderRef) {
        String tpDecl = model.typeParamDeclarations();
        String roRef = model.roTypeRef();

        sb.append("\n");
        sb.append("    private static final class _DefaultResolver").append(tpDecl)
                .append(" implements ").append(roRef).append(" {\n");
        sb.append("        private final ").append(builderRef).append(" _b;\n");
        for (RecordModel.PropertyModel p : model.properties) {
            if (p.defaultKind() == ConfigModel.DefaultKind.DEFAULT_METHOD) {
                sb.append("        private ").append(p.typeSource()).append(" _v_").append(p.name()).append(";\n");
                sb.append("        private boolean _r_").append(p.name()).append(";\n");
                sb.append("        private boolean _in_").append(p.name()).append(";\n");
            }
        }

        sb.append("\n        _DefaultResolver(").append(builderRef).append(" _b) {\n");
        sb.append("            this._b = _b;\n");
        sb.append("        }\n\n");

        for (RecordModel.PropertyModel p : model.properties) {
            sb.append("        @Override\n");
            sb.append("        public ").append(p.typeSource()).append(" ").append(p.name()).append("() {\n");
            if (p.defaultKind() != ConfigModel.DefaultKind.DEFAULT_METHOD) {
                sb.append("            return this._b._f_").append(p.name()).append(";\n");
            } else {
                sb.append("            if (this._b._s_").append(p.name()).append(") {\n");
                sb.append("                return this._b._f_").append(p.name()).append(";\n");
                sb.append("            }\n");
                sb.append("            if (!this._r_").append(p.name()).append(") {\n");
                sb.append("                if (this._in_").append(p.name()).append(") {\n");
                sb.append("                    throw new IllegalStateException(\"Cyclic default method dependency on property '")
                        .append(p.name()).append("'\");\n");
                sb.append("                }\n");
                sb.append("                this._in_").append(p.name()).append(" = true;\n");
                sb.append("                this._v_").append(p.name()).append(" = ")
                        .append(model.roQualifiedName).append(".super.").append(p.name()).append("();\n");
                sb.append("                this._r_").append(p.name()).append(" = true;\n");
                sb.append("            }\n");
                sb.append("            return this._v_").append(p.name()).append(";\n");
            }
            sb.append("        }\n\n");
        }

        if (model.declaresCloneBuilder) {
            sb.append("        @Override\n");
            sb.append("        public ").append(builderRef).append(" cloneBuilder() {\n");
            sb.append("            throw new UnsupportedOperationException(\"cloneBuilder() cannot be called inside a default property initializer\");\n");
            sb.append("        }\n\n");
        }

        if (model.declaresFreeze) {
            sb.append("        @Override\n");
            sb.append("        public ").append(roRef).append(" freeze() {\n");
            sb.append("            throw new UnsupportedOperationException(\"freeze() cannot be called inside a default property initializer\");\n");
            sb.append("        }\n");
        }

        sb.append("    }\n");
    }

    private static void emitEquals(StringBuilder sb, RecordModel model, String selfFieldPrefix, String indent) {
        sb.append(indent).append("@Override\n");
        sb.append(indent).append("public boolean equals(Object _o) {\n");
        sb.append(indent).append("    if (this == _o) {\n");
        sb.append(indent).append("        return true;\n");
        sb.append(indent).append("    }\n");
        sb.append(indent).append("    if (!(_o instanceof ").append(model.recordSimpleName)
                .append(") && !(_o instanceof _Frozen)) {\n");
        sb.append(indent).append("        return false;\n");
        sb.append(indent).append("    }\n");
        sb.append(indent).append("    ").append(model.roQualifiedName).append(model.wildcardTypeArgs())
                .append(" _other = (").append(model.roQualifiedName).append(model.wildcardTypeArgs()).append(") _o;\n");
        if (model.properties.isEmpty()) {
            sb.append(indent).append("    return true;\n");
        } else {
            sb.append(indent).append("    return ");
            for (int i = 0; i < model.properties.size(); i++) {
                if (i > 0) {
                    sb.append("\n").append(indent).append("            && ");
                }
                RecordModel.PropertyModel p = model.properties.get(i);
                String a = selfFieldPrefix + p.name();
                String b = "_other." + p.name() + "()";
                if (p.typeKind() == TypeKind.FLOAT) {
                    sb.append("Float.compare(").append(a).append(", ").append(b).append(") == 0");
                } else if (p.typeKind() == TypeKind.DOUBLE) {
                    sb.append("Double.compare(").append(a).append(", ").append(b).append(") == 0");
                } else if (p.typeKind().isPrimitive()) {
                    sb.append(a).append(" == ").append(b);
                } else if (p.isPrimitiveArray()) {
                    sb.append("java.util.Arrays.equals(").append(a).append(", ").append(b).append(")");
                } else if (p.isArray()) {
                    sb.append("java.util.Arrays.deepEquals(").append(a).append(", ").append(b).append(")");
                } else {
                    sb.append("java.util.Objects.equals(").append(a).append(", ").append(b).append(")");
                }
            }
            sb.append(";\n");
        }
        sb.append(indent).append("}\n\n");
    }

    private static void emitFrozenHashCode(StringBuilder sb, RecordModel model, String indent) {
        sb.append(indent).append("@Override\n");
        sb.append(indent).append("public int hashCode() {\n");
        sb.append(indent).append("    int _h = 1;\n");
        for (RecordModel.PropertyModel p : model.properties) {
            String f = "this._f_" + p.name();
            String elemHash = switch (p.typeKind()) {
                case BOOLEAN -> "Boolean.hashCode(" + f + ")";
                case BYTE -> "Byte.hashCode(" + f + ")";
                case SHORT -> "Short.hashCode(" + f + ")";
                case CHAR -> "Character.hashCode(" + f + ")";
                case INT -> "Integer.hashCode(" + f + ")";
                case LONG -> "Long.hashCode(" + f + ")";
                case FLOAT -> "Float.hashCode(" + f + ")";
                case DOUBLE -> "Double.hashCode(" + f + ")";
                default -> {
                    if (p.isPrimitiveArray()) {
                        yield "java.util.Arrays.hashCode(" + f + ")";
                    } else if (p.isArray()) {
                        yield "java.util.Arrays.deepHashCode(" + f + ")";
                    } else {
                        yield "java.util.Objects.hashCode(" + f + ")";
                    }
                }
            };
            sb.append(indent).append("    _h = 31 * _h + ").append(elemHash).append(";\n");
        }
        sb.append(indent).append("    return _h;\n");
        sb.append(indent).append("}\n\n");
    }

    private static void emitToString(
            StringBuilder sb,
            RecordModel model,
            String label,
            String selfFieldPrefix,
            String indent) {
        sb.append(indent).append("@Override\n");
        sb.append(indent).append("public String toString() {\n");
        sb.append(indent).append("    return \"").append(label).append("{");
        for (int i = 0; i < model.properties.size(); i++) {
            RecordModel.PropertyModel p = model.properties.get(i);
            if (i > 0) {
                sb.append(", ");
            }
            String f = selfFieldPrefix + p.name();
            String valExpr;
            if (p.isPrimitiveArray()) {
                valExpr = "java.util.Arrays.toString(" + f + ")";
            } else if (p.isArray()) {
                valExpr = "java.util.Arrays.deepToString(" + f + ")";
            } else {
                valExpr = f;
            }
            sb.append(p.name()).append("=\" + ").append(valExpr).append(" + \"");
        }
        sb.append("}\";\n");
        sb.append(indent).append("}\n");
    }

    private static void emitPackageAndHeader(StringBuilder sb, String packageName, SourceVersion targetVersion) {
        if (!packageName.isEmpty()) {
            sb.append("package ").append(packageName).append(";\n\n");
        }
        if (targetVersion != null && targetVersion.compareTo(SourceVersion.RELEASE_9) >= 0) {
            sb.append("@javax.annotation.processing.Generated(\"").append(GENERATOR_NAME).append("\")\n");
        } else {
            sb.append("@javax.annotation.Generated(\"").append(GENERATOR_NAME).append("\")\n");
        }
    }

    private static void emitTransformerConstants(StringBuilder sb, RecordModel model, String indent) {
        boolean any = false;
        for (RecordModel.PropertyModel p : model.properties) {
            if (p.transformerQualifiedName() != null) {
                sb.append(indent).append("private static final ")
                        .append(p.transformerQualifiedName()).append(" _T_").append(p.name())
                        .append(" = new ").append(p.transformerQualifiedName()).append("();\n");
                any = true;
            }
        }
        if (any) {
            sb.append("\n");
        }
    }

    private static boolean hasProperty(RecordModel model, String name) {
        for (RecordModel.PropertyModel p : model.properties) {
            if (p.name().equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static String boxedTypeName(RecordModel.PropertyModel p) {
        return switch (p.typeKind()) {
            case BOOLEAN -> "Boolean";
            case BYTE -> "Byte";
            case SHORT -> "Short";
            case CHAR -> "Character";
            case INT -> "Integer";
            case LONG -> "Long";
            case FLOAT -> "Float";
            case DOUBLE -> "Double";
            default -> p.typeSource();
        };
    }
}
