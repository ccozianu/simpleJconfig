package me.mywiki.configurator.processor;

import java.util.ArrayList;
import java.util.List;
import javax.lang.model.type.TypeKind;

/**
 * Emits zero-reflection, JDK 8+ compatible static member record classes (with nested {@code Builder},
 * {@code _Frozen}, and {@code _DefaultResolver}) for validated {@link RecordModel} instances
 * inside an {@code Sjc<TopLevel>} shadow namespace.
 */
final class RecordSourceEmitter {

    private RecordSourceEmitter() {
    }

    static void emitRecordMemberClass(StringBuilder sb, RecordModel model, String ind) {
        String vis = model.isPublic ? "public " : "";
        String tpDecl = model.typeParamDeclarations();
        String tpArgs = model.typeParamArgs();
        String diamond = model.typeParams.isEmpty() ? "" : "<>";
        String roRef = model.roTypeRef();
        String recordRef = model.recordTypeRef();
        String builderRef = model.builderTypeRef();
        String builderWitness = tpArgs.isEmpty() ? "" : tpArgs;
        String mInd = ind + "    ";

        List<RecordModel.PostBuildHook> validationHooks = new ArrayList<>();
        List<RecordModel.PostBuildHook> builderHooks = new ArrayList<>();
        for (RecordModel.PostBuildHook h : model.postBuildHooks) {
            if (h.isBuilderHook()) {
                builderHooks.add(h);
            } else {
                validationHooks.add(h);
            }
        }

        sb.append(ind).append(vis).append("static final class ").append(model.recordSimpleName).append(tpDecl)
                .append(" implements ").append(roRef).append(" {\n\n");

        emitTransformerConstants(sb, model, mInd);

        // Direct mutable fields (enabling e.g. cell.solvedDepsCount++)
        for (RecordModel.PropertyModel p : model.properties) {
            sb.append(mInd).append(vis).append(p.typeSource()).append(" ").append(p.name()).append(";\n");
        }
        if (!model.properties.isEmpty()) {
            sb.append("\n");
        }

        // Static factory methods
        String staticTp = tpDecl.isEmpty() ? "" : tpDecl + " ";
        boolean hasBuilderProp = hasProperty(model, "builder");
        boolean hasCreateProp = hasProperty(model, "create");

        if (!hasBuilderProp) {
            sb.append(mInd).append("public static ").append(staticTp).append(builderRef).append(" builder() {\n");
            sb.append(mInd).append("    return new ").append(model.builderSimpleName).append(diamond).append("();\n");
            sb.append(mInd).append("}\n\n");
        }

        if (!hasCreateProp) {
            sb.append(mInd).append("public static ").append(staticTp).append(builderRef).append(" create() {\n");
            sb.append(mInd).append("    return new ").append(model.builderSimpleName).append(diamond).append("();\n");
            sb.append(mInd).append("}\n\n");
        }

        if (!model.hasFromCollisionOnRecord) {
            sb.append(mInd).append("public static ").append(staticTp).append(builderRef)
                    .append(" from(").append(roRef).append(" _src) {\n");
            sb.append(mInd).append("    return new ").append(model.builderSimpleName).append(diamond).append("(_src);\n");
            sb.append(mInd).append("}\n\n");
        }

        if (!model.hasCopyOfCollision) {
            sb.append(mInd).append("public static ").append(staticTp).append(recordRef)
                    .append(" copyOf(").append(roRef).append(" _src) {\n");
            sb.append(mInd).append("    return new ").append(model.recordSimpleName).append(diamond).append("(_src);\n");
            sb.append(mInd).append("}\n\n");
        }

        if (!model.hasFreezeOfCollision) {
            sb.append(mInd).append("public static ").append(staticTp).append(roRef)
                    .append(" freezeOf(").append(roRef).append(" _src) {\n");
            sb.append(mInd).append("    java.util.Objects.requireNonNull(_src, \"source must not be null\");\n");
            sb.append(mInd).append("    if (_src instanceof _Frozen) {\n");
            sb.append(mInd).append("        return _src;\n");
            sb.append(mInd).append("    }\n");
            sb.append(mInd).append("    return new _Frozen").append(diamond).append("(_src);\n");
            sb.append(mInd).append("}\n\n");
        }

        // Default no-arg constructor: routes through the exact same validated builder pipeline
        sb.append(mInd).append(vis).append(model.recordSimpleName).append("() {\n");
        sb.append(mInd).append("    this(").append(model.builderSimpleName).append(".").append(builderWitness).append("_prepareDefault());\n");
        sb.append(mInd).append("}\n\n");

        // Copy constructor from any I<Name>RO (validates non-null for non-@Nullable reference properties)
        sb.append(mInd).append(vis).append(model.recordSimpleName).append("(").append(roRef).append(" _src) {\n");
        sb.append(mInd).append("    java.util.Objects.requireNonNull(_src, \"source must not be null\");\n");
        for (RecordModel.PropertyModel p : model.properties) {
            if (!p.typeKind().isPrimitive() && !p.nullable()) {
                sb.append(mInd).append("    this.").append(p.name()).append(" = java.util.Objects.requireNonNull(_src.")
                        .append(p.name()).append("(), \"Property '").append(p.name()).append("' must not be null\");\n");
            } else {
                sb.append(mInd).append("    this.").append(p.name()).append(" = _src.").append(p.name()).append("();\n");
            }
        }
        if (!validationHooks.isEmpty()) {
            sb.append(mInd).append("    _runValidationHooks();\n");
        }
        sb.append(mInd).append("}\n\n");

        // Package-private constructor from already-validated builder
        sb.append(mInd).append(model.recordSimpleName).append("(").append(builderRef).append(" _b) {\n");
        for (RecordModel.PropertyModel p : model.properties) {
            sb.append(mInd).append("    this.").append(p.name()).append(" = _b._f_").append(p.name()).append(";\n");
        }
        if (!validationHooks.isEmpty()) {
            sb.append(mInd).append("    _runValidationHooks();\n");
        }
        sb.append(mInd).append("}\n\n");

        if (!validationHooks.isEmpty()) {
            sb.append(mInd).append("private void _runValidationHooks() {\n");
            for (RecordModel.PostBuildHook hook : validationHooks) {
                sb.append(mInd).append("    this.").append(hook.methodName()).append("();\n");
            }
            sb.append(mInd).append("}\n\n");
        }

        // Record-style getters implementing I<Name>RO + JavaBean void setters
        for (RecordModel.PropertyModel p : model.properties) {
            sb.append(mInd).append("@java.lang.Override\n");
            sb.append(mInd).append("public ").append(p.typeSource()).append(" ").append(p.name()).append("() {\n");
            sb.append(mInd).append("    return this.").append(p.name()).append(";\n");
            sb.append(mInd).append("}\n\n");

            if (p.transformerNeedsCast()) {
                sb.append(mInd).append("@java.lang.SuppressWarnings(\"unchecked\")\n");
            }
            sb.append(mInd).append("public void ").append(p.setterName())
                    .append("(").append(p.typeSource()).append(" _val) {\n");
            boolean enforceNonNull = !p.typeKind().isPrimitive() && !p.nullable();
            if (p.transformerQualifiedName() != null) {
                sb.append(mInd).append("    ").append(p.typeSource()).append(" _transformed = ");
                if (p.transformerNeedsCast()) {
                    sb.append("(").append(boxedTypeName(p)).append(") ");
                }
                sb.append("_T_").append(p.name()).append(".apply(_val);\n");
                if (enforceNonNull) {
                    sb.append(mInd).append("    this.").append(p.name())
                            .append(" = java.util.Objects.requireNonNull(_transformed, \"Property '")
                            .append(p.name()).append("' must not be null\");\n");
                } else {
                    sb.append(mInd).append("    this.").append(p.name()).append(" = _transformed;\n");
                }
            } else {
                if (enforceNonNull) {
                    sb.append(mInd).append("    this.").append(p.name())
                            .append(" = java.util.Objects.requireNonNull(_val, \"Property '")
                            .append(p.name()).append("' must not be null\");\n");
                } else {
                    sb.append(mInd).append("    this.").append(p.name()).append(" = _val;\n");
                }
            }
            sb.append(mInd).append("}\n\n");
        }

        // cloneBuilder()
        if (model.declaresCloneBuilder) {
            sb.append(mInd).append("@java.lang.Override\n");
        }
        sb.append(mInd).append("public ").append(builderRef).append(" cloneBuilder() {\n");
        sb.append(mInd).append("    return new ").append(model.builderSimpleName).append(diamond).append("(this);\n");
        sb.append(mInd).append("}\n\n");

        // freeze() -> detached immutable I<Name>RO snapshot
        if (model.declaresFreeze) {
            sb.append(mInd).append("@java.lang.Override\n");
        }
        sb.append(mInd).append("public ").append(roRef).append(" freeze() {\n");
        sb.append(mInd).append("    return new _Frozen").append(diamond).append("(this);\n");
        sb.append(mInd).append("}\n\n");

        // Forwarding @InstanceMethod methods
        ProcessorSupport.emitInstanceMethods(sb, model.instanceMethods, mInd);

        // Mutable records intentionally inherit Object identity equals() and hashCode(),
        // unless explicitly overridden via @InstanceMethod.
        // Frozen snapshots (_Frozen) acquire value-based equals() and hashCode().

        // Cycle-safe toString() unless explicitly overridden via @InstanceMethod
        if (!ProcessorSupport.hasObjectOverride(model.instanceMethods, ProcessorSupport.ObjectOverrideKind.TO_STRING)) {
            emitToString(sb, model, model.recordSimpleName, "this.", mInd);
        }

        // Nested Builder class
        emitNestedBuilder(sb, model, builderHooks, mInd);

        // Nested immutable _Frozen snapshot
        emitFrozenClass(sb, model, mInd);

        sb.append(ind).append("}\n");
    }

    private static void emitNestedBuilder(
            StringBuilder sb,
            RecordModel model,
            List<RecordModel.PostBuildHook> builderHooks,
            String ind) {
        String tpDecl = model.typeParamDeclarations();
        String tpArgs = model.typeParamArgs();
        String diamond = model.typeParams.isEmpty() ? "" : "<>";
        String builderSelf = model.builderTypeRef();
        String recordRef = model.recordTypeRef();
        String roRef = model.roTypeRef();
        String mInd = ind + "    ";

        List<RecordModel.PropertyModel> defaultMethodProps = new ArrayList<>();
        for (RecordModel.PropertyModel p : model.properties) {
            if (p.defaultKind() == ConfigModel.DefaultKind.DEFAULT_METHOD) {
                defaultMethodProps.add(p);
            }
        }

        sb.append("\n");
        sb.append(ind).append("public static final class ").append(model.builderSimpleName).append(tpDecl).append(" {\n\n");

        emitTransformerConstants(sb, model, mInd);

        for (RecordModel.PropertyModel p : model.properties) {
            sb.append(mInd).append(p.typeSource()).append(" _f_").append(p.name()).append(";\n");
            sb.append(mInd).append("boolean _s_").append(p.name()).append(";\n");
        }
        if (!model.properties.isEmpty()) {
            sb.append("\n");
        }

        sb.append(mInd).append(model.builderSimpleName).append("() {\n");
        sb.append(mInd).append("}\n\n");

        sb.append(mInd).append("private ").append(model.builderSimpleName).append("(").append(builderSelf).append(" _copy) {\n");
        for (RecordModel.PropertyModel p : model.properties) {
            sb.append(mInd).append("    this._f_").append(p.name()).append(" = _copy._f_").append(p.name()).append(";\n");
            sb.append(mInd).append("    this._s_").append(p.name()).append(" = _copy._s_").append(p.name()).append(";\n");
        }
        sb.append(mInd).append("}\n\n");

        sb.append(mInd).append(model.builderSimpleName).append("(").append(roRef).append(" _src) {\n");
        sb.append(mInd).append("    java.util.Objects.requireNonNull(_src, \"source must not be null\");\n");
        for (RecordModel.PropertyModel p : model.properties) {
            sb.append(mInd).append("    this._f_").append(p.name()).append(" = _src.").append(p.name()).append("();\n");
            sb.append(mInd).append("    this._s_").append(p.name()).append(" = true;\n");
        }
        sb.append(mInd).append("}\n\n");

        String staticTp = tpDecl.isEmpty() ? "" : tpDecl + " ";
        boolean hasCreateProp = hasProperty(model, "create");
        boolean hasBuilderProp = hasProperty(model, "builder");

        sb.append(mInd).append("static ").append(staticTp).append(builderSelf).append(" _prepareDefault() {\n");
        sb.append(mInd).append("    ").append(builderSelf).append(" _work = new ").append(model.builderSimpleName).append(diamond).append("();\n");
        sb.append(mInd).append("    _work._prepareForBuild();\n");
        sb.append(mInd).append("    return _work;\n");
        sb.append(mInd).append("}\n\n");

        if (!hasCreateProp) {
            sb.append(mInd).append("public static ").append(staticTp).append(builderSelf).append(" create() {\n");
            sb.append(mInd).append("    return new ").append(model.builderSimpleName).append(diamond).append("();\n");
            sb.append(mInd).append("}\n\n");
        }

        if (!hasBuilderProp) {
            sb.append(mInd).append("public static ").append(staticTp).append(builderSelf).append(" builder() {\n");
            sb.append(mInd).append("    return new ").append(model.builderSimpleName).append(diamond).append("();\n");
            sb.append(mInd).append("}\n\n");
        }

        if (!model.hasFromCollisionOnBuilder) {
            sb.append(mInd).append("public static ").append(staticTp).append(builderSelf)
                    .append(" from(").append(roRef).append(" _src) {\n");
            sb.append(mInd).append("    return new ").append(model.builderSimpleName).append(diamond).append("(_src);\n");
            sb.append(mInd).append("}\n\n");
        }

        for (RecordModel.PropertyModel p : model.properties) {
            if (p.transformerNeedsCast()) {
                sb.append(mInd).append("@java.lang.SuppressWarnings(\"unchecked\")\n");
            }
            sb.append(mInd).append("public ").append(builderSelf).append(" ").append(p.name())
                    .append("(").append(p.typeSource()).append(" _val) {\n");
            if (p.transformerQualifiedName() != null) {
                sb.append(mInd).append("    this._f_").append(p.name()).append(" = ");
                if (p.transformerNeedsCast()) {
                    sb.append("(").append(boxedTypeName(p)).append(") ");
                }
                sb.append("_T_").append(p.name()).append(".apply(_val);\n");
            } else {
                sb.append(mInd).append("    this._f_").append(p.name()).append(" = _val;\n");
            }
            sb.append(mInd).append("    this._s_").append(p.name()).append(" = true;\n");
            sb.append(mInd).append("    return this;\n");
            sb.append(mInd).append("}\n\n");

            sb.append(mInd).append("public ").append(p.typeSource()).append(" ").append(p.name()).append("() {\n");
            sb.append(mInd).append("    return this._f_").append(p.name()).append(";\n");
            sb.append(mInd).append("}\n\n");

            if (!hasProperty(model, p.isSetName())) {
                sb.append(mInd).append("public boolean ").append(p.isSetName()).append("() {\n");
                sb.append(mInd).append("    return this._s_").append(p.name()).append(";\n");
                sb.append(mInd).append("}\n\n");
            }
        }

        sb.append(mInd).append("void _prepareForBuild() {\n");
        for (RecordModel.PropertyModel p : model.properties) {
            if (p.defaultKind() == ConfigModel.DefaultKind.STRING
                    || p.defaultKind() == ConfigModel.DefaultKind.INTEGER
                    || p.defaultKind() == ConfigModel.DefaultKind.BOOLEAN) {
                sb.append(mInd).append("    if (!this._s_").append(p.name()).append(") {\n");
                sb.append(mInd).append("        this._f_").append(p.name()).append(" = ").append(p.defaultLiteral()).append(";\n");
                sb.append(mInd).append("        this._s_").append(p.name()).append(" = true;\n");
                sb.append(mInd).append("    }\n");
            } else if (p.defaultKind() == ConfigModel.DefaultKind.CLASS) {
                sb.append(mInd).append("    if (!this._s_").append(p.name()).append(") {\n");
                sb.append(mInd).append("        this._f_").append(p.name()).append(" = new ").append(p.defaultLiteral())
                        .append(p.defaultClassGeneric() ? "<>()" : "()").append(";\n");
                sb.append(mInd).append("        this._s_").append(p.name()).append(" = true;\n");
                sb.append(mInd).append("    }\n");
            }
        }
        if (!defaultMethodProps.isEmpty()) {
            sb.append(mInd).append("    _DefaultResolver").append(tpArgs).append(" _res = new _DefaultResolver").append(diamond).append("(this);\n");
            for (RecordModel.PropertyModel p : defaultMethodProps) {
                sb.append(mInd).append("    ").append(p.typeSource()).append(" _d_").append(p.name())
                        .append(" = this._s_").append(p.name())
                        .append(" ? this._f_").append(p.name())
                        .append(" : _res.").append(p.name()).append("();\n");
            }
            for (RecordModel.PropertyModel p : defaultMethodProps) {
                sb.append(mInd).append("    if (!this._s_").append(p.name()).append(") {\n");
                sb.append(mInd).append("        this._f_").append(p.name()).append(" = _d_").append(p.name()).append(";\n");
                sb.append(mInd).append("        this._s_").append(p.name()).append(" = true;\n");
                sb.append(mInd).append("    }\n");
            }
        }
        for (RecordModel.PostBuildHook hook : builderHooks) {
            sb.append(mInd).append("    ").append(hook.declaringInterfaceQualifiedName())
                    .append('.').append(hook.methodName()).append("(this);\n");
        }
        List<RecordModel.PropertyModel> requiredProps = new ArrayList<>();
        for (RecordModel.PropertyModel p : model.properties) {
            if (!p.nullable()) {
                requiredProps.add(p);
            }
        }
        if (!requiredProps.isEmpty()) {
            sb.append(mInd).append("    java.util.List<java.lang.String> _missing = null;\n");
            for (RecordModel.PropertyModel p : requiredProps) {
                sb.append(mInd).append("    if (!this._s_").append(p.name()).append(") {\n");
                sb.append(mInd).append("        if (_missing == null) {\n");
                sb.append(mInd).append("            _missing = new java.util.ArrayList<>();\n");
                sb.append(mInd).append("        }\n");
                sb.append(mInd).append("        _missing.add(\"").append(p.name()).append("\");\n");
                if (!p.typeKind().isPrimitive()) {
                    sb.append(mInd).append("    } else if (this._f_").append(p.name()).append(" == null) {\n");
                    sb.append(mInd).append("        if (_missing == null) {\n");
                    sb.append(mInd).append("            _missing = new java.util.ArrayList<>();\n");
                    sb.append(mInd).append("        }\n");
                    sb.append(mInd).append("        _missing.add(\"").append(p.name()).append(" (null)\");\n");
                }
                sb.append(mInd).append("    }\n");
            }
            sb.append(mInd).append("    if (_missing != null) {\n");
            sb.append(mInd).append("        throw new me.mywiki.configurator.ReflectiveConfigurator.MissingPropertyException(\n");
            sb.append(mInd).append("                \"Record ").append(model.recordSimpleName)
                    .append(" missing required properties: \" + _missing);\n");
            sb.append(mInd).append("    }\n");
        }
        sb.append(mInd).append("}\n\n");

        sb.append(mInd).append("public ").append(recordRef).append(" done() {\n");
        sb.append(mInd).append("    ").append(builderSelf).append(" _work = new ").append(model.builderSimpleName).append(diamond).append("(this);\n");
        sb.append(mInd).append("    _work._prepareForBuild();\n");
        sb.append(mInd).append("    return new ").append(model.recordSimpleName).append(diamond).append("(_work);\n");
        sb.append(mInd).append("}\n\n");

        sb.append(mInd).append("public ").append(roRef).append(" doneFrozen() {\n");
        sb.append(mInd).append("    return done().freeze();\n");
        sb.append(mInd).append("}\n");

        if (!defaultMethodProps.isEmpty()) {
            emitDefaultResolver(sb, model, builderSelf, mInd);
        }

        sb.append(ind).append("}\n");
    }

    private static void emitFrozenClass(StringBuilder sb, RecordModel model, String ind) {
        String tpDecl = model.typeParamDeclarations();
        String diamond = model.typeParams.isEmpty() ? "" : "<>";
        String roRef = model.roTypeRef();
        String builderRef = model.builderTypeRef();
        String mInd = ind + "    ";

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
        sb.append(ind).append("private static final class _Frozen").append(tpDecl)
                .append(" implements ").append(roRef).append(" {\n\n");

        for (RecordModel.PropertyModel p : model.properties) {
            sb.append(mInd).append("private final ").append(p.typeSource()).append(" _f_").append(p.name()).append(";\n");
        }
        if (!model.properties.isEmpty()) {
            sb.append("\n");
        }

        sb.append(mInd).append("_Frozen(").append(roRef).append(" _src) {\n");
        for (RecordModel.PropertyModel p : model.properties) {
            String srcRead = "_src." + p.name() + "()";
            String frozenExpr = switch (p.freezeCopyKind()) {
                case LIST -> "_freezeList(" + srcRead + ")";
                case SET -> "_freezeSet(" + srcRead + ")";
                case MAP -> "_freezeMap(" + srcRead + ")";
                case PRIMITIVE_ARRAY -> "(" + srcRead + " == null ? null : " + srcRead + ".clone())";
                case NONE -> srcRead;
            };
            sb.append(mInd).append("    this._f_").append(p.name()).append(" = ").append(frozenExpr).append(";\n");
        }
        sb.append(mInd).append("}\n\n");

        for (RecordModel.PropertyModel p : model.properties) {
            sb.append(mInd).append("@java.lang.Override\n");
            sb.append(mInd).append("public ").append(p.typeSource()).append(" ").append(p.name()).append("() {\n");
            sb.append(mInd).append("    return this._f_").append(p.name()).append(";\n");
            sb.append(mInd).append("}\n\n");
        }

        sb.append(mInd).append("public ").append(builderRef).append(" cloneBuilder() {\n");
        sb.append(mInd).append("    return new ").append(model.builderSimpleName).append(diamond).append("(this);\n");
        sb.append(mInd).append("}\n\n");

        sb.append(mInd).append("public ").append(roRef).append(" freeze() {\n");
        sb.append(mInd).append("    return this;\n");
        sb.append(mInd).append("}\n\n");

        emitEquals(sb, model, "this._f_", mInd);
        emitFrozenHashCode(sb, model, mInd);
        emitToString(sb, model, model.recordSimpleName + "[frozen]", "this._f_", mInd);

        if (needsListHelper) {
            sb.append("\n");
            sb.append(mInd).append("private static <E> java.util.List<E> _freezeList(java.util.List<E> _l) {\n");
            sb.append(mInd).append("    return _l == null ? null : java.util.Collections.unmodifiableList(new java.util.ArrayList<E>(_l));\n");
            sb.append(mInd).append("}\n");
        }
        if (needsSetHelper) {
            sb.append("\n");
            sb.append(mInd).append("private static <E> java.util.Set<E> _freezeSet(java.util.Set<E> _s) {\n");
            sb.append(mInd).append("    return _s == null ? null : java.util.Collections.unmodifiableSet(new java.util.LinkedHashSet<E>(_s));\n");
            sb.append(mInd).append("}\n");
        }
        if (needsMapHelper) {
            sb.append("\n");
            sb.append(mInd).append("private static <K, V> java.util.Map<K, V> _freezeMap(java.util.Map<K, V> _m) {\n");
            sb.append(mInd).append("    return _m == null ? null : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<K, V>(_m));\n");
            sb.append(mInd).append("}\n");
        }

        sb.append(ind).append("}\n");
    }

    private static void emitDefaultResolver(StringBuilder sb, RecordModel model, String builderRef, String ind) {
        String tpDecl = model.typeParamDeclarations();
        String roRef = model.roTypeRef();
        String mInd = ind + "    ";

        sb.append("\n");
        sb.append(ind).append("private static final class _DefaultResolver").append(tpDecl)
                .append(" implements ").append(roRef).append(" {\n");
        sb.append(mInd).append("private final ").append(builderRef).append(" _b;\n");
        for (RecordModel.PropertyModel p : model.properties) {
            if (p.defaultKind() == ConfigModel.DefaultKind.DEFAULT_METHOD) {
                sb.append(mInd).append("private ").append(p.typeSource()).append(" _v_").append(p.name()).append(";\n");
                sb.append(mInd).append("private boolean _r_").append(p.name()).append(";\n");
                sb.append(mInd).append("private boolean _in_").append(p.name()).append(";\n");
            }
        }

        sb.append("\n").append(mInd).append("_DefaultResolver(").append(builderRef).append(" _b) {\n");
        sb.append(mInd).append("    this._b = _b;\n");
        sb.append(mInd).append("}\n\n");

        for (RecordModel.PropertyModel p : model.properties) {
            sb.append(mInd).append("@java.lang.Override\n");
            sb.append(mInd).append("public ").append(p.typeSource()).append(" ").append(p.name()).append("() {\n");
            if (p.defaultKind() != ConfigModel.DefaultKind.DEFAULT_METHOD) {
                sb.append(mInd).append("    return this._b._f_").append(p.name()).append(";\n");
            } else {
                sb.append(mInd).append("    if (this._b._s_").append(p.name()).append(") {\n");
                sb.append(mInd).append("        return this._b._f_").append(p.name()).append(";\n");
                sb.append(mInd).append("    }\n");
                sb.append(mInd).append("    if (!this._r_").append(p.name()).append(") {\n");
                sb.append(mInd).append("        if (this._in_").append(p.name()).append(") {\n");
                sb.append(mInd).append("            throw new java.lang.IllegalStateException(\"Cyclic default method dependency on property '")
                        .append(p.name()).append("'\");\n");
                sb.append(mInd).append("        }\n");
                sb.append(mInd).append("        this._in_").append(p.name()).append(" = true;\n");
                sb.append(mInd).append("        this._v_").append(p.name()).append(" = ")
                        .append(model.roQualifiedName).append(".super.").append(p.name()).append("();\n");
                sb.append(mInd).append("        this._r_").append(p.name()).append(" = true;\n");
                sb.append(mInd).append("    }\n");
                sb.append(mInd).append("    return this._v_").append(p.name()).append(";\n");
            }
            sb.append(mInd).append("}\n\n");
        }

        sb.append(mInd).append("public ").append(builderRef).append(" cloneBuilder() {\n");
        sb.append(mInd).append("    throw new java.lang.UnsupportedOperationException(\"cloneBuilder() cannot be called inside a default property initializer\");\n");
        sb.append(mInd).append("}\n\n");

        sb.append(mInd).append("public ").append(roRef).append(" freeze() {\n");
        sb.append(mInd).append("    throw new java.lang.UnsupportedOperationException(\"freeze() cannot be called inside a default property initializer\");\n");
        sb.append(mInd).append("}\n");

        sb.append(ind).append("}\n");
    }

    private static void emitEquals(StringBuilder sb, RecordModel model, String selfFieldPrefix, String indent) {
        List<RecordModel.PropertyModel> eqProps = new ArrayList<>();
        for (RecordModel.PropertyModel p : model.properties) {
            if (!p.excludeFromEquals()) {
                eqProps.add(p);
            }
        }
        sb.append(indent).append("@java.lang.Override\n");
        sb.append(indent).append("public boolean equals(java.lang.Object _o) {\n");
        sb.append(indent).append("    if (this == _o) {\n");
        sb.append(indent).append("        return true;\n");
        sb.append(indent).append("    }\n");
        sb.append(indent).append("    if (!(_o instanceof _Frozen)) {\n");
        sb.append(indent).append("        return false;\n");
        sb.append(indent).append("    }\n");
        sb.append(indent).append("    _Frozen").append(model.wildcardTypeArgs())
                .append(" _other = (_Frozen").append(model.wildcardTypeArgs()).append(") _o;\n");
        if (eqProps.isEmpty()) {
            sb.append(indent).append("    return true;\n");
        } else {
            sb.append(indent).append("    return ");
            for (int i = 0; i < eqProps.size(); i++) {
                if (i > 0) {
                    sb.append("\n").append(indent).append("            && ");
                }
                RecordModel.PropertyModel p = eqProps.get(i);
                String a = selfFieldPrefix + p.name();
                String b = "_other._f_" + p.name();
                if (p.typeKind() == TypeKind.FLOAT) {
                    sb.append("java.lang.Float.compare(").append(a).append(", ").append(b).append(") == 0");
                } else if (p.typeKind() == TypeKind.DOUBLE) {
                    sb.append("java.lang.Double.compare(").append(a).append(", ").append(b).append(") == 0");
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
        sb.append(indent).append("@java.lang.Override\n");
        sb.append(indent).append("public int hashCode() {\n");
        sb.append(indent).append("    int _h = 1;\n");
        for (RecordModel.PropertyModel p : model.properties) {
            if (p.excludeFromEquals()) {
                continue;
            }
            String f = "this._f_" + p.name();
            String elemHash = switch (p.typeKind()) {
                case BOOLEAN -> "java.lang.Boolean.hashCode(" + f + ")";
                case BYTE -> "java.lang.Byte.hashCode(" + f + ")";
                case SHORT -> "java.lang.Short.hashCode(" + f + ")";
                case CHAR -> "java.lang.Character.hashCode(" + f + ")";
                case INT -> "java.lang.Integer.hashCode(" + f + ")";
                case LONG -> "java.lang.Long.hashCode(" + f + ")";
                case FLOAT -> "java.lang.Float.hashCode(" + f + ")";
                case DOUBLE -> "java.lang.Double.hashCode(" + f + ")";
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
        List<RecordModel.PropertyModel> strProps = new ArrayList<>();
        for (RecordModel.PropertyModel p : model.properties) {
            if (!p.excludeFromToString()) {
                strProps.add(p);
            }
        }
        sb.append(indent).append("@java.lang.Override\n");
        sb.append(indent).append("public java.lang.String toString() {\n");
        if (strProps.isEmpty()) {
            sb.append(indent).append("    return \"").append(label).append("{}\";\n");
            sb.append(indent).append("}\n");
            return;
        }
        sb.append(indent).append("    if (!me.mywiki.configurator.ToStringSupport.enter(this)) {\n");
        sb.append(indent).append("        return \"").append(label)
                .append("@\" + java.lang.Integer.toHexString(java.lang.System.identityHashCode(this)) + \"[cycle]\";\n");
        sb.append(indent).append("    }\n");
        sb.append(indent).append("    try {\n");
        sb.append(indent).append("        return \"").append(label).append("{");
        for (int i = 0; i < strProps.size(); i++) {
            RecordModel.PropertyModel p = strProps.get(i);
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
        sb.append(indent).append("    } finally {\n");
        sb.append(indent).append("        me.mywiki.configurator.ToStringSupport.exit(this);\n");
        sb.append(indent).append("    }\n");
        sb.append(indent).append("}\n");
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
            case BOOLEAN -> "java.lang.Boolean";
            case BYTE -> "java.lang.Byte";
            case SHORT -> "java.lang.Short";
            case CHAR -> "java.lang.Character";
            case INT -> "java.lang.Integer";
            case LONG -> "java.lang.Long";
            case FLOAT -> "java.lang.Float";
            case DOUBLE -> "java.lang.Double";
            default -> p.typeSource();
        };
    }
}
