package me.mywiki.configurator.processor;

import java.util.ArrayList;
import java.util.List;
import javax.lang.model.type.TypeKind;

/**
 * Emits zero-reflection, JDK 8+ compatible static member classes (and nested {@code Builder}s)
 * for validated {@link ConfigModel} instances inside an {@code Sjc<TopLevel>} shadow namespace.
 */
final class SourceEmitter {

    private SourceEmitter() {
    }

    /**
     * Appends the concrete immutable implementation {@code static final class <ImplName>}
     * (including its nested {@code Builder} in single-interface mode, or {@code BuilderImpl} in paired mode)
     * at the given indentation level.
     */
    static void emitConfigMemberClass(StringBuilder sb, ConfigModel model, String ind) {
        String vis = model.isPublic ? "public " : "";
        String tpDecl = model.typeParamDeclarations();
        String tpArgs = model.typeParamArgs();
        String diamond = model.typeParams.isEmpty() ? "" : "<>";
        String configRef = model.configTypeRef();
        String builderReturnType = model.builderTypeRef();

        List<RecordModel.PostBuildHook> validationHooks = new ArrayList<>();
        List<RecordModel.PostBuildHook> builderHooks = new ArrayList<>();
        for (RecordModel.PostBuildHook h : model.postBuildHooks) {
            if (h.isBuilderHook()) {
                builderHooks.add(h);
            } else {
                validationHooks.add(h);
            }
        }

        List<ConfigModel.PropertyModel> defaultMethodProps = new ArrayList<>();
        for (ConfigModel.PropertyModel p : model.properties) {
            if (p.defaultKind() == ConfigModel.DefaultKind.DEFAULT_METHOD) {
                defaultMethodProps.add(p);
            }
        }

        sb.append(ind).append(vis).append("static final class ").append(model.implSimpleName).append(tpDecl)
                .append(" implements ").append(configRef).append(" {\n\n");

        String mInd = ind + "    ";

        // Final fields
        for (ConfigModel.PropertyModel p : model.properties) {
            sb.append(mInd).append("private final ").append(p.typeSource()).append(" _f_").append(p.name()).append(";\n");
        }
        if (!model.properties.isEmpty()) {
            sb.append("\n");
        }

        // Static factory methods
        String staticTp = tpDecl.isEmpty() ? "" : tpDecl + " ";
        boolean hasBuilderProp = hasProperty(model, "builder");
        boolean hasCreateProp = hasProperty(model, "create");
        String newBuilderTarget = model.pairedMode ? "BuilderImpl" : model.builderSimpleName;

        sb.append(mInd).append("public static ").append(staticTp).append(builderReturnType).append(" __newBuilder() {\n");
        sb.append(mInd).append("    return new ").append(newBuilderTarget).append(diamond).append("();\n");
        sb.append(mInd).append("}\n\n");

        if (!hasBuilderProp) {
            sb.append(mInd).append("public static ").append(staticTp).append(builderReturnType).append(" builder() {\n");
            sb.append(mInd).append("    return new ").append(newBuilderTarget).append(diamond).append("();\n");
            sb.append(mInd).append("}\n\n");
        }

        if (!hasCreateProp) {
            sb.append(mInd).append("public static ").append(staticTp).append(builderReturnType).append(" create() {\n");
            sb.append(mInd).append("    return new ").append(newBuilderTarget).append(diamond).append("();\n");
            sb.append(mInd).append("}\n\n");
        }

        if (!model.hasFromCollisionOnImpl) {
            sb.append(mInd).append("public static ").append(staticTp).append(builderReturnType)
                    .append(" from(").append(configRef).append(" _src) {\n");
            sb.append(mInd).append("    return new ").append(newBuilderTarget).append(diamond).append("(_src);\n");
            sb.append(mInd).append("}\n\n");
        }

        // Constructor from builder
        String builderParamType = newBuilderTarget + tpArgs;
        sb.append(mInd).append(model.implSimpleName).append("(").append(builderParamType).append(" _b) {\n");
        if (!model.pairedMode) {
            for (ConfigModel.PropertyModel p : model.properties) {
                sb.append(mInd).append("    this._f_").append(p.name()).append(" = _b._f_").append(p.name()).append(";\n");
            }
        } else if (defaultMethodProps.isEmpty()) {
            for (ConfigModel.PropertyModel p : model.properties) {
                sb.append(mInd).append("    this._f_").append(p.name()).append(" = ").append(nonDefaultValueExpr(p)).append(";\n");
            }
        } else {
            for (ConfigModel.PropertyModel p : model.properties) {
                if (p.defaultKind() != ConfigModel.DefaultKind.DEFAULT_METHOD) {
                    sb.append(mInd).append("    this._f_").append(p.name()).append(" = ").append(nonDefaultValueExpr(p)).append(";\n");
                }
            }
            sb.append(mInd).append("    _DefaultResolver").append(tpArgs).append(" _res = new _DefaultResolver").append(diamond).append("(_b");
            for (ConfigModel.PropertyModel p : model.properties) {
                if (p.defaultKind() != ConfigModel.DefaultKind.DEFAULT_METHOD) {
                    sb.append(", this._f_").append(p.name());
                }
            }
            sb.append(");\n");
            for (ConfigModel.PropertyModel p : defaultMethodProps) {
                sb.append(mInd).append("    this._f_").append(p.name()).append(" = _res.").append(p.name()).append("();\n");
            }
        }
        for (RecordModel.PostBuildHook hook : validationHooks) {
            sb.append(mInd).append("    this.").append(hook.methodName()).append("();\n");
        }
        sb.append(mInd).append("}\n\n");

        // Property getters
        for (ConfigModel.PropertyModel p : model.properties) {
            sb.append(mInd).append("@java.lang.Override\n");
            sb.append(mInd).append("public ").append(p.typeSource()).append(" ").append(p.name()).append("() {\n");
            sb.append(mInd).append("    return this._f_").append(p.name()).append(";\n");
            sb.append(mInd).append("}\n\n");
        }

        // cloneBuilder()
        if (!model.pairedMode || model.hasCloneBuilder) {
            if (model.hasCloneBuilder) {
                sb.append(mInd).append("@java.lang.Override\n");
            }
            sb.append(mInd).append("public ").append(builderReturnType).append(" cloneBuilder() {\n");
            sb.append(mInd).append("    return new ").append(newBuilderTarget).append(diamond).append("(this);\n");
            sb.append(mInd).append("}\n\n");
        }

        // Forwarding @InstanceMethod methods
        ProcessorSupport.emitInstanceMethods(sb, model.instanceMethods, mInd);

        if (!ProcessorSupport.hasObjectOverride(model.instanceMethods, ProcessorSupport.ObjectOverrideKind.EQUALS)) {
            emitEquals(sb, model, mInd);
        }
        if (!ProcessorSupport.hasObjectOverride(model.instanceMethods, ProcessorSupport.ObjectOverrideKind.HASH_CODE)) {
            emitHashCode(sb, model, mInd);
        }
        if (!ProcessorSupport.hasObjectOverride(model.instanceMethods, ProcessorSupport.ObjectOverrideKind.TO_STRING)) {
            emitToString(sb, model, mInd);
        }

        if (model.pairedMode) {
            if (!defaultMethodProps.isEmpty()) {
                emitPairedDefaultResolver(sb, model, builderParamType, mInd);
            }
            emitPairedBuilderImpl(sb, model, builderHooks, mInd);
        } else {
            emitNestedBuilder(sb, model, defaultMethodProps, builderHooks, mInd);
        }

        sb.append(ind).append("}\n");
    }

    private static void emitNestedBuilder(
            StringBuilder sb,
            ConfigModel model,
            List<ConfigModel.PropertyModel> defaultMethodProps,
            List<RecordModel.PostBuildHook> builderHooks,
            String ind) {
        String tpDecl = model.typeParamDeclarations();
        String tpArgs = model.typeParamArgs();
        String diamond = model.typeParams.isEmpty() ? "" : "<>";
        String builderSelf = model.builderSimpleName + tpArgs;
        String configRef = model.configTypeRef();
        String doneReturnRef = model.implTypeRef();
        String mInd = ind + "    ";

        sb.append("\n");
        sb.append(ind).append("public static final class ").append(model.builderSimpleName).append(tpDecl).append(" {\n\n");

        emitTransformerConstants(sb, model, mInd);
        emitBuilderFields(sb, model, mInd);

        sb.append(mInd).append(model.builderSimpleName).append("() {\n");
        sb.append(mInd).append("}\n\n");

        sb.append(mInd).append("private ").append(model.builderSimpleName).append("(").append(builderSelf).append(" _copy) {\n");
        for (ConfigModel.PropertyModel p : model.properties) {
            sb.append(mInd).append("    this._f_").append(p.name()).append(" = _copy._f_").append(p.name()).append(";\n");
            sb.append(mInd).append("    this._s_").append(p.name()).append(" = _copy._s_").append(p.name()).append(";\n");
        }
        sb.append(mInd).append("}\n\n");

        sb.append(mInd).append(model.builderSimpleName).append("(").append(configRef).append(" _src) {\n");
        sb.append(mInd).append("    java.util.Objects.requireNonNull(_src, \"source must not be null\");\n");
        for (ConfigModel.PropertyModel p : model.properties) {
            sb.append(mInd).append("    this._f_").append(p.name()).append(" = _src.").append(p.name()).append("();\n");
            sb.append(mInd).append("    this._s_").append(p.name()).append(" = true;\n");
        }
        sb.append(mInd).append("}\n\n");

        String staticTp = tpDecl.isEmpty() ? "" : tpDecl + " ";
        boolean hasCreateProp = hasProperty(model, "create");
        boolean hasBuilderProp = hasProperty(model, "builder");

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
                    .append(" from(").append(configRef).append(" _src) {\n");
            sb.append(mInd).append("    return new ").append(model.builderSimpleName).append(diamond).append("(_src);\n");
            sb.append(mInd).append("}\n\n");
        }

        emitBuilderSetters(sb, model, builderSelf, false, mInd);
        for (ConfigModel.PropertyModel p : model.properties) {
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
        for (ConfigModel.PropertyModel p : model.properties) {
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
            for (ConfigModel.PropertyModel p : defaultMethodProps) {
                sb.append(mInd).append("    ").append(p.typeSource()).append(" _d_").append(p.name())
                        .append(" = this._s_").append(p.name())
                        .append(" ? this._f_").append(p.name())
                        .append(" : _res.").append(p.name()).append("();\n");
            }
            for (ConfigModel.PropertyModel p : defaultMethodProps) {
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
        emitRequiredChecks(sb, model, mInd + "    ");
        sb.append(mInd).append("}\n\n");

        sb.append(mInd).append("public ").append(doneReturnRef).append(" done() {\n");
        sb.append(mInd).append("    ").append(builderSelf).append(" _work = new ").append(model.builderSimpleName).append(diamond).append("(this);\n");
        sb.append(mInd).append("    _work._prepareForBuild();\n");
        sb.append(mInd).append("    return new ").append(model.implSimpleName).append(diamond).append("(_work);\n");
        sb.append(mInd).append("}\n");

        if (!defaultMethodProps.isEmpty()) {
            emitBuilderDefaultResolver(sb, model, builderSelf, mInd);
        }

        sb.append(ind).append("}\n");
    }

    private static void emitPairedBuilderImpl(
            StringBuilder sb,
            ConfigModel model,
            List<RecordModel.PostBuildHook> pairedBuilderHooks,
            String ind) {
        String tpDecl = model.typeParamDeclarations();
        String diamond = model.typeParams.isEmpty() ? "" : "<>";
        String configRef = model.configTypeRef();
        String builderReturnType = model.builderTypeRef();
        String mInd = ind + "    ";

        sb.append("\n");
        sb.append(ind).append("static final class BuilderImpl").append(tpDecl)
                .append(" implements ").append(builderReturnType).append(" {\n\n");
        emitTransformerConstants(sb, model, mInd);
        emitBuilderFields(sb, model, mInd);

        sb.append(mInd).append("BuilderImpl() {\n");
        sb.append(mInd).append("}\n\n");

        sb.append(mInd).append("BuilderImpl(").append(configRef).append(" _src) {\n");
        sb.append(mInd).append("    java.util.Objects.requireNonNull(_src, \"source must not be null\");\n");
        for (ConfigModel.PropertyModel p : model.properties) {
            sb.append(mInd).append("    this._f_").append(p.name()).append(" = _src.").append(p.name()).append("();\n");
            sb.append(mInd).append("    this._s_").append(p.name()).append(" = true;\n");
        }
        sb.append(mInd).append("}\n\n");

        emitBuilderSetters(sb, model, builderReturnType, true, mInd);

        sb.append(mInd).append("@java.lang.Override\n");
        sb.append(mInd).append("public ").append(configRef).append(" done() {\n");
        for (RecordModel.PostBuildHook hook : pairedBuilderHooks) {
            sb.append(mInd).append("    ").append(hook.declaringInterfaceQualifiedName())
                    .append('.').append(hook.methodName()).append("(this);\n");
        }
        emitRequiredChecks(sb, model, mInd + "    ");
        sb.append(mInd).append("    return new ").append(model.implSimpleName).append(diamond).append("(this);\n");
        sb.append(mInd).append("}\n");

        sb.append(ind).append("}\n");
    }

    private static void emitBuilderDefaultResolver(StringBuilder sb, ConfigModel model, String builderRef, String ind) {
        String tpDecl = model.typeParamDeclarations();
        String configRef = model.configTypeRef();
        String mInd = ind + "    ";

        sb.append("\n");
        sb.append(ind).append("private static final class _DefaultResolver").append(tpDecl)
                .append(" implements ").append(configRef).append(" {\n");
        sb.append(mInd).append("private final ").append(builderRef).append(" _b;\n");
        for (ConfigModel.PropertyModel p : model.properties) {
            if (p.defaultKind() == ConfigModel.DefaultKind.DEFAULT_METHOD) {
                sb.append(mInd).append("private ").append(p.typeSource()).append(" _v_").append(p.name()).append(";\n");
                sb.append(mInd).append("private boolean _r_").append(p.name()).append(";\n");
                sb.append(mInd).append("private boolean _in_").append(p.name()).append(";\n");
            }
        }
        sb.append("\n").append(mInd).append("_DefaultResolver(").append(builderRef).append(" _b) {\n");
        sb.append(mInd).append("    this._b = _b;\n");
        sb.append(mInd).append("}\n\n");

        for (ConfigModel.PropertyModel p : model.properties) {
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
                        .append(model.configQualifiedName).append(".super.").append(p.name()).append("();\n");
                sb.append(mInd).append("        this._r_").append(p.name()).append(" = true;\n");
                sb.append(mInd).append("    }\n");
                sb.append(mInd).append("    return this._v_").append(p.name()).append(";\n");
            }
            sb.append(mInd).append("}\n\n");
        }

        sb.append(mInd).append("public ").append(builderRef).append(" cloneBuilder() {\n");
        sb.append(mInd).append("    throw new java.lang.UnsupportedOperationException(\"cloneBuilder() cannot be called inside a default property initializer\");\n");
        sb.append(mInd).append("}\n");
        sb.append(ind).append("}\n");
    }

    private static void emitPairedDefaultResolver(
            StringBuilder sb,
            ConfigModel model,
            String builderParamType,
            String ind) {
        String tpDecl = model.typeParamDeclarations();
        String configRef = model.configTypeRef();
        String builderReturnType = model.builderTypeRef();
        String mInd = ind + "    ";

        sb.append("\n");
        sb.append(ind).append("private static final class _DefaultResolver").append(tpDecl)
                .append(" implements ").append(configRef).append(" {\n");
        sb.append(mInd).append("private final ").append(builderParamType).append(" _b;\n");
        for (ConfigModel.PropertyModel p : model.properties) {
            if (p.defaultKind() != ConfigModel.DefaultKind.DEFAULT_METHOD) {
                sb.append(mInd).append("private final ").append(p.typeSource()).append(" _f_").append(p.name()).append(";\n");
            } else {
                sb.append(mInd).append("private ").append(p.typeSource()).append(" _v_").append(p.name()).append(";\n");
                sb.append(mInd).append("private boolean _r_").append(p.name()).append(";\n");
                sb.append(mInd).append("private boolean _in_").append(p.name()).append(";\n");
            }
        }
        sb.append("\n").append(mInd).append("_DefaultResolver(").append(builderParamType).append(" _b");
        for (ConfigModel.PropertyModel p : model.properties) {
            if (p.defaultKind() != ConfigModel.DefaultKind.DEFAULT_METHOD) {
                sb.append(", ").append(p.typeSource()).append(" _p_").append(p.name());
            }
        }
        sb.append(") {\n");
        sb.append(mInd).append("    this._b = _b;\n");
        for (ConfigModel.PropertyModel p : model.properties) {
            if (p.defaultKind() != ConfigModel.DefaultKind.DEFAULT_METHOD) {
                sb.append(mInd).append("    this._f_").append(p.name()).append(" = _p_").append(p.name()).append(";\n");
            }
        }
        sb.append(mInd).append("}\n\n");

        for (ConfigModel.PropertyModel p : model.properties) {
            sb.append(mInd).append("@java.lang.Override\n");
            sb.append(mInd).append("public ").append(p.typeSource()).append(" ").append(p.name()).append("() {\n");
            if (p.defaultKind() != ConfigModel.DefaultKind.DEFAULT_METHOD) {
                sb.append(mInd).append("    return this._f_").append(p.name()).append(";\n");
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
                        .append(model.configQualifiedName).append(".super.").append(p.name()).append("();\n");
                sb.append(mInd).append("        this._r_").append(p.name()).append(" = true;\n");
                sb.append(mInd).append("    }\n");
                sb.append(mInd).append("    return this._v_").append(p.name()).append(";\n");
            }
            sb.append(mInd).append("}\n\n");
        }

        if (model.hasCloneBuilder) {
            sb.append(mInd).append("@java.lang.Override\n");
            sb.append(mInd).append("public ").append(builderReturnType).append(" cloneBuilder() {\n");
            sb.append(mInd).append("    throw new java.lang.UnsupportedOperationException(\"cloneBuilder() cannot be called inside a default property initializer\");\n");
            sb.append(mInd).append("}\n");
        }
        sb.append(ind).append("}\n");
    }

    private static String nonDefaultValueExpr(ConfigModel.PropertyModel p) {
        return switch (p.defaultKind()) {
            case NONE -> "_b._f_" + p.name();
            case STRING, INTEGER, BOOLEAN -> "_b._s_" + p.name() + " ? _b._f_" + p.name() + " : " + p.defaultLiteral();
            case CLASS -> "_b._s_" + p.name() + " ? _b._f_" + p.name() + " : new "
                    + p.defaultLiteral() + (p.defaultClassGeneric() ? "<>()" : "()");
            case DEFAULT_METHOD -> throw new AssertionError();
        };
    }

    private static void emitTransformerConstants(StringBuilder sb, ConfigModel model, String indent) {
        boolean any = false;
        for (ConfigModel.PropertyModel p : model.properties) {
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

    private static void emitBuilderFields(StringBuilder sb, ConfigModel model, String indent) {
        for (ConfigModel.PropertyModel p : model.properties) {
            sb.append(indent).append(p.typeSource()).append(" _f_").append(p.name()).append(";\n");
            sb.append(indent).append("boolean _s_").append(p.name()).append(";\n");
        }
        if (!model.properties.isEmpty()) {
            sb.append("\n");
        }
    }

    private static void emitBuilderSetters(
            StringBuilder sb,
            ConfigModel model,
            String returnType,
            boolean isOverride,
            String indent) {
        for (ConfigModel.PropertyModel p : model.properties) {
            if (p.transformerNeedsCast()) {
                sb.append(indent).append("@java.lang.SuppressWarnings(\"unchecked\")\n");
            }
            if (isOverride) {
                sb.append(indent).append("@java.lang.Override\n");
            }
            sb.append(indent).append("public ").append(returnType).append(" ").append(p.name())
                    .append("(").append(p.typeSource()).append(" _val) {\n");
            if (p.transformerQualifiedName() != null) {
                sb.append(indent).append("    this._f_").append(p.name()).append(" = ");
                if (p.transformerNeedsCast()) {
                    sb.append("(").append(boxedTypeName(p)).append(") ");
                }
                sb.append("_T_").append(p.name()).append(".apply(_val);\n");
            } else {
                sb.append(indent).append("    this._f_").append(p.name()).append(" = _val;\n");
            }
            sb.append(indent).append("    this._s_").append(p.name()).append(" = true;\n");
            sb.append(indent).append("    return this;\n");
            sb.append(indent).append("}\n\n");
        }
    }

    private static void emitRequiredChecks(StringBuilder sb, ConfigModel model, String indent) {
        List<ConfigModel.PropertyModel> required = new ArrayList<>();
        for (ConfigModel.PropertyModel p : model.properties) {
            if (p.isRequired()) {
                required.add(p);
            }
        }
        if (!required.isEmpty()) {
            sb.append(indent).append("java.util.List<java.lang.String> _missing = null;\n");
            for (ConfigModel.PropertyModel p : required) {
                sb.append(indent).append("if (!this._s_").append(p.name()).append(") {\n");
                sb.append(indent).append("    if (_missing == null) {\n");
                sb.append(indent).append("        _missing = new java.util.ArrayList<>();\n");
                sb.append(indent).append("    }\n");
                sb.append(indent).append("    _missing.add(\"").append(p.name()).append("\");\n");
                if (!p.typeKind().isPrimitive()) {
                    sb.append(indent).append("} else if (this._f_").append(p.name()).append(" == null) {\n");
                    sb.append(indent).append("    if (_missing == null) {\n");
                    sb.append(indent).append("        _missing = new java.util.ArrayList<>();\n");
                    sb.append(indent).append("    }\n");
                    sb.append(indent).append("    _missing.add(\"").append(p.name()).append(" (null)\");\n");
                }
                sb.append(indent).append("}\n");
            }
            sb.append(indent).append("if (_missing != null) {\n");
            sb.append(indent).append("    throw new me.mywiki.configurator.ReflectiveConfigurator.MissingPropertyException(\n");
            sb.append(indent).append("            \"Configuration missing the following properties: \" + _missing);\n");
            sb.append(indent).append("}\n");
        }
    }

    private static void emitEquals(StringBuilder sb, ConfigModel model, String ind) {
        List<ConfigModel.PropertyModel> eqProps = new ArrayList<>();
        for (ConfigModel.PropertyModel p : model.properties) {
            if (!p.excludeFromEquals()) {
                eqProps.add(p);
            }
        }
        sb.append(ind).append("@java.lang.Override\n");
        sb.append(ind).append("public boolean equals(java.lang.Object _o) {\n");
        sb.append(ind).append("    if (this == _o) {\n");
        sb.append(ind).append("        return true;\n");
        sb.append(ind).append("    }\n");
        sb.append(ind).append("    if (!(_o instanceof ").append(model.implSimpleName).append(")) {\n");
        sb.append(ind).append("        return false;\n");
        sb.append(ind).append("    }\n");
        sb.append(ind).append("    ").append(model.implSimpleName).append(model.wildcardTypeArgs())
                .append(" _other = (").append(model.implSimpleName).append(model.wildcardTypeArgs()).append(") _o;\n");
        if (eqProps.isEmpty()) {
            sb.append(ind).append("    return true;\n");
        } else {
            sb.append(ind).append("    return ");
            for (int i = 0; i < eqProps.size(); i++) {
                if (i > 0) {
                    sb.append("\n").append(ind).append("            && ");
                }
                ConfigModel.PropertyModel p = eqProps.get(i);
                String a = "this._f_" + p.name();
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
        sb.append(ind).append("}\n\n");
    }

    private static void emitHashCode(StringBuilder sb, ConfigModel model, String ind) {
        sb.append(ind).append("@java.lang.Override\n");
        sb.append(ind).append("public int hashCode() {\n");
        sb.append(ind).append("    int _h = 1;\n");
        for (ConfigModel.PropertyModel p : model.properties) {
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
            sb.append(ind).append("    _h = 31 * _h + ").append(elemHash).append(";\n");
        }
        sb.append(ind).append("    return _h;\n");
        sb.append(ind).append("}\n\n");
    }

    private static void emitToString(StringBuilder sb, ConfigModel model, String ind) {
        String displayName = model.conventionMode ? model.implSimpleName : model.configSimpleDisplayName;
        List<ConfigModel.PropertyModel> strProps = new ArrayList<>();
        for (ConfigModel.PropertyModel p : model.properties) {
            if (!p.excludeFromToString()) {
                strProps.add(p);
            }
        }
        sb.append(ind).append("@java.lang.Override\n");
        sb.append(ind).append("public java.lang.String toString() {\n");
        if (strProps.isEmpty()) {
            sb.append(ind).append("    return \"").append(displayName).append("{}\";\n");
            sb.append(ind).append("}\n");
            return;
        }
        sb.append(ind).append("    if (!me.mywiki.configurator.ToStringSupport.enter(this)) {\n");
        sb.append(ind).append("        return \"").append(displayName)
                .append("@\" + java.lang.Integer.toHexString(java.lang.System.identityHashCode(this)) + \"[cycle]\";\n");
        sb.append(ind).append("    }\n");
        sb.append(ind).append("    try {\n");
        sb.append(ind).append("        return \"").append(displayName).append("{");
        for (int i = 0; i < strProps.size(); i++) {
            ConfigModel.PropertyModel p = strProps.get(i);
            if (i > 0) {
                sb.append(", ");
            }
            String f = "this._f_" + p.name();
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
        sb.append(ind).append("    } finally {\n");
        sb.append(ind).append("        me.mywiki.configurator.ToStringSupport.exit(this);\n");
        sb.append(ind).append("    }\n");
        sb.append(ind).append("}\n");
    }

    private static boolean hasProperty(ConfigModel model, String name) {
        for (ConfigModel.PropertyModel p : model.properties) {
            if (p.name().equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static String boxedTypeName(ConfigModel.PropertyModel p) {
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
