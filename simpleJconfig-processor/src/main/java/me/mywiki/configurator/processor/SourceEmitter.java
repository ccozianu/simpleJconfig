package me.mywiki.configurator.processor;

import java.util.ArrayList;
import java.util.List;
import javax.lang.model.SourceVersion;
import javax.lang.model.type.TypeKind;

/**
 * Generates clean, zero-reflection, JDK 8+ compatible Java source files for validated {@link ConfigModel} instances.
 */
final class SourceEmitter {

    private static final String GENERATOR_NAME = SimpleConfigProcessor.class.getCanonicalName();

    private SourceEmitter() {
    }

    /**
     * Emits the standalone builder class for single-interface mode ({@code <BuilderName>.java}).
     */
    static String emitStandaloneBuilder(ConfigModel model, SourceVersion targetVersion) {
        StringBuilder sb = new StringBuilder();
        String vis = model.isPublic ? "public " : "";
        String tpDecl = model.typeParamDeclarations();
        String tpArgs = model.typeParamArgs();
        String diamond = model.typeParams.isEmpty() ? "" : "<>";
        String builderSelf = model.builderSimpleName + tpArgs;
        String configRef = model.configTypeRef();
        String doneReturnRef = model.conventionMode ? model.implTypeRef() : configRef;

        List<ConfigModel.PropertyModel> defaultMethodProps = new ArrayList<>();
        for (ConfigModel.PropertyModel p : model.properties) {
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
        emitBuilderFields(sb, model, "    ");

        // Constructors
        sb.append("    private ").append(model.builderSimpleName).append("() {\n");
        sb.append("    }\n\n");

        sb.append("    private ").append(model.builderSimpleName).append("(").append(builderSelf).append(" _copy) {\n");
        for (ConfigModel.PropertyModel p : model.properties) {
            sb.append("        this._f_").append(p.name()).append(" = _copy._f_").append(p.name()).append(";\n");
            sb.append("        this._s_").append(p.name()).append(" = _copy._s_").append(p.name()).append(";\n");
        }
        sb.append("    }\n\n");

        sb.append("    private ").append(model.builderSimpleName).append("(").append(configRef).append(" _src) {\n");
        sb.append("        java.util.Objects.requireNonNull(_src, \"source must not be null\");\n");
        for (ConfigModel.PropertyModel p : model.properties) {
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

        sb.append("    public static ").append(staticTp).append(builderSelf).append(" __from(").append(configRef).append(" _src) {\n");
        sb.append("        return new ").append(model.builderSimpleName).append(diamond).append("(_src);\n");
        sb.append("    }\n\n");

        if (!model.hasFromCollisionOnBuilder) {
            sb.append("    public static ").append(staticTp).append(builderSelf).append(" from(").append(configRef).append(" _src) {\n");
            sb.append("        return new ").append(model.builderSimpleName).append(diamond).append("(_src);\n");
            sb.append("    }\n\n");
        }

        // Fluent setters + 0-arg builder getters + is<Prop>Set() checks
        emitBuilderSetters(sb, model, builderSelf, false, "    ");
        for (ConfigModel.PropertyModel p : model.properties) {
            sb.append("    public ").append(p.typeSource()).append(" ").append(p.name()).append("() {\n");
            sb.append("        return this._f_").append(p.name()).append(";\n");
            sb.append("    }\n\n");

            if (!hasProperty(model, p.isSetName())) {
                sb.append("    public boolean ").append(p.isSetName()).append("() {\n");
                sb.append("        return this._s_").append(p.name()).append(";\n");
                sb.append("    }\n\n");
            }
        }

        // Staged initialization & completeness check on isolated working builder
        sb.append("    void _prepareForBuild() {\n");
        for (ConfigModel.PropertyModel p : model.properties) {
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
        if (!defaultMethodProps.isEmpty()) {
            sb.append("        _DefaultResolver").append(tpArgs).append(" _res = new _DefaultResolver").append(diamond).append("(this);\n");
            for (ConfigModel.PropertyModel p : defaultMethodProps) {
                sb.append("        ").append(p.typeSource()).append(" _d_").append(p.name())
                        .append(" = this._s_").append(p.name())
                        .append(" ? this._f_").append(p.name())
                        .append(" : _res.").append(p.name()).append("();\n");
            }
            for (ConfigModel.PropertyModel p : defaultMethodProps) {
                sb.append("        if (!this._s_").append(p.name()).append(") {\n");
                sb.append("            this._f_").append(p.name()).append(" = _d_").append(p.name()).append(";\n");
                sb.append("            this._s_").append(p.name()).append(" = true;\n");
                sb.append("        }\n");
            }
        }
        for (RecordModel.PostBuildHook hook : builderHooks) {
            sb.append("        ").append(hook.declaringInterfaceQualifiedName())
                    .append('.').append(hook.methodName()).append("(this);\n");
        }
        emitRequiredChecks(sb, model, "        ");
        sb.append("    }\n\n");

        // done() operating on isolated working copy so builder stays reusable
        sb.append("    public ").append(doneReturnRef).append(" done() {\n");
        sb.append("        ").append(builderSelf).append(" _work = new ").append(model.builderSimpleName).append(diamond).append("(this);\n");
        sb.append("        _work._prepareForBuild();\n");
        sb.append("        return new ").append(model.implSimpleName).append(diamond).append("(_work);\n");
        sb.append("    }\n");

        if (!defaultMethodProps.isEmpty()) {
            emitBuilderDefaultResolver(sb, model, builderSelf);
        }

        sb.append("}\n");
        return sb.toString();
    }

    /**
     * Emits the concrete immutable implementation class ({@code <ImplName>.java}).
     * In paired-interface mode, also includes the nested {@code BuilderImpl} implementing the user's builder interface.
     */
    static String emitConfigImpl(ConfigModel model, SourceVersion targetVersion) {
        StringBuilder sb = new StringBuilder();
        String vis = model.isPublic ? "public " : "";
        String tpDecl = model.typeParamDeclarations();
        String tpArgs = model.typeParamArgs();
        String diamond = model.typeParams.isEmpty() ? "" : "<>";
        String configRef = model.configTypeRef();
        String builderReturnType = model.builderTypeRef();
        String builderWitness = tpArgs.isEmpty() ? "" : tpArgs;

        List<RecordModel.PostBuildHook> validationHooks = new ArrayList<>();
        List<RecordModel.PostBuildHook> pairedBuilderHooks = new ArrayList<>();
        for (RecordModel.PostBuildHook h : model.postBuildHooks) {
            if (h.isBuilderHook()) {
                pairedBuilderHooks.add(h);
            } else {
                validationHooks.add(h);
            }
        }

        emitPackageAndHeader(sb, model.packageName, targetVersion);
        sb.append(vis).append("final class ").append(model.implSimpleName).append(tpDecl)
                .append(" implements ").append(configRef).append(" {\n\n");

        // Final fields
        for (ConfigModel.PropertyModel p : model.properties) {
            sb.append("    private final ").append(p.typeSource()).append(" _f_").append(p.name()).append(";\n");
        }
        if (!model.properties.isEmpty()) {
            sb.append("\n");
        }

        // Static factory methods
        String staticTp = tpDecl.isEmpty() ? "" : tpDecl + " ";
        boolean hasBuilderProp = hasProperty(model, "builder");
        boolean hasCreateProp = hasProperty(model, "create");
        if (model.pairedMode) {
            sb.append("    public static ").append(staticTp).append(builderReturnType).append(" __newBuilder() {\n");
            sb.append("        return new BuilderImpl").append(diamond).append("();\n");
            sb.append("    }\n\n");

            if (!hasBuilderProp) {
                sb.append("    public static ").append(staticTp).append(builderReturnType).append(" builder() {\n");
                sb.append("        return new BuilderImpl").append(diamond).append("();\n");
                sb.append("    }\n\n");
            }

            if (!hasCreateProp) {
                sb.append("    public static ").append(staticTp).append(builderReturnType).append(" create() {\n");
                sb.append("        return new BuilderImpl").append(diamond).append("();\n");
                sb.append("    }\n\n");
            }

            if (!model.hasFromCollisionOnImpl) {
                sb.append("    public static ").append(staticTp).append(builderReturnType).append(" from(").append(configRef).append(" _src) {\n");
                sb.append("        return new BuilderImpl").append(diamond).append("(_src);\n");
                sb.append("    }\n\n");
            }
        } else {
            sb.append("    public static ").append(staticTp).append(builderReturnType).append(" __newBuilder() {\n");
            sb.append("        return ").append(model.builderSimpleName).append(".").append(builderWitness).append("__create();\n");
            sb.append("    }\n\n");

            if (!hasBuilderProp) {
                sb.append("    public static ").append(staticTp).append(builderReturnType).append(" builder() {\n");
                sb.append("        return ").append(model.builderSimpleName).append(".").append(builderWitness).append("__create();\n");
                sb.append("    }\n\n");
            }

            if (!hasCreateProp) {
                sb.append("    public static ").append(staticTp).append(builderReturnType).append(" create() {\n");
                sb.append("        return ").append(model.builderSimpleName).append(".").append(builderWitness).append("__create();\n");
                sb.append("    }\n\n");
            }

            if (!model.hasFromCollisionOnImpl) {
                sb.append("    public static ").append(staticTp).append(builderReturnType).append(" from(").append(configRef).append(" _src) {\n");
                sb.append("        return ").append(model.builderSimpleName).append(".").append(builderWitness).append("__from(_src);\n");
                sb.append("    }\n\n");
            }
        }

        // Constructor from builder
        String builderParamType = model.pairedMode
                ? "BuilderImpl" + tpArgs
                : model.builderSimpleName + tpArgs;
        List<ConfigModel.PropertyModel> defaultMethodProps = new ArrayList<>();
        for (ConfigModel.PropertyModel p : model.properties) {
            if (p.defaultKind() == ConfigModel.DefaultKind.DEFAULT_METHOD) {
                defaultMethodProps.add(p);
            }
        }

        sb.append("    ").append(model.implSimpleName).append("(").append(builderParamType).append(" _b) {\n");
        if (!model.pairedMode) {
            // Standalone builder already resolved defaults, ran @PostBuild builder hooks, and validated required fields.
            for (ConfigModel.PropertyModel p : model.properties) {
                sb.append("        this._f_").append(p.name()).append(" = _b._f_").append(p.name()).append(";\n");
            }
        } else if (defaultMethodProps.isEmpty()) {
            for (ConfigModel.PropertyModel p : model.properties) {
                sb.append("        this._f_").append(p.name()).append(" = ").append(nonDefaultValueExpr(p)).append(";\n");
            }
        } else {
            for (ConfigModel.PropertyModel p : model.properties) {
                if (p.defaultKind() != ConfigModel.DefaultKind.DEFAULT_METHOD) {
                    sb.append("        this._f_").append(p.name()).append(" = ").append(nonDefaultValueExpr(p)).append(";\n");
                }
            }
            sb.append("        _DefaultResolver").append(tpArgs).append(" _res = new _DefaultResolver").append(diamond).append("(_b");
            for (ConfigModel.PropertyModel p : model.properties) {
                if (p.defaultKind() != ConfigModel.DefaultKind.DEFAULT_METHOD) {
                    sb.append(", this._f_").append(p.name());
                }
            }
            sb.append(");\n");
            for (ConfigModel.PropertyModel p : defaultMethodProps) {
                sb.append("        this._f_").append(p.name()).append(" = _res.").append(p.name()).append("();\n");
            }
        }
        if (!validationHooks.isEmpty()) {
            for (RecordModel.PostBuildHook hook : validationHooks) {
                sb.append("        this.").append(hook.methodName()).append("();\n");
            }
        }
        sb.append("    }\n\n");

        // Property getters
        for (ConfigModel.PropertyModel p : model.properties) {
            sb.append("    @Override\n");
            sb.append("    public ").append(p.typeSource()).append(" ").append(p.name()).append("() {\n");
            sb.append("        return this._f_").append(p.name()).append(";\n");
            sb.append("    }\n\n");
        }

        // cloneBuilder() — always emitted on single-interface concrete classes (and in paired mode when declared)
        if (!model.pairedMode || model.hasCloneBuilder) {
            if (model.hasCloneBuilder) {
                sb.append("    @Override\n");
            }
            sb.append("    public ").append(builderReturnType).append(" cloneBuilder() {\n");
            if (model.pairedMode) {
                sb.append("        return new BuilderImpl").append(diamond).append("(this);\n");
            } else {
                sb.append("        return ").append(model.builderSimpleName).append(".").append(builderWitness).append("__from(this);\n");
            }
            sb.append("    }\n\n");
        }

        // equals, hashCode, toString
        emitEquals(sb, model);
        emitHashCode(sb, model);
        emitToString(sb, model);

        // Paired-mode _DefaultResolver (only needed in paired mode when default-method properties exist)
        if (model.pairedMode && !defaultMethodProps.isEmpty()) {
            emitPairedDefaultResolver(sb, model, builderParamType);
        }

        // Nested BuilderImpl for paired-interface mode
        if (model.pairedMode) {
            sb.append("\n");
            sb.append("    static final class BuilderImpl").append(tpDecl)
                    .append(" implements ").append(builderReturnType).append(" {\n\n");
            emitTransformerConstants(sb, model, "        ");
            emitBuilderFields(sb, model, "        ");

            sb.append("        BuilderImpl() {\n");
            sb.append("        }\n\n");

            sb.append("        BuilderImpl(").append(configRef).append(" _src) {\n");
            sb.append("            java.util.Objects.requireNonNull(_src, \"source must not be null\");\n");
            for (ConfigModel.PropertyModel p : model.properties) {
                sb.append("            this._f_").append(p.name()).append(" = _src.").append(p.name()).append("();\n");
                sb.append("            this._s_").append(p.name()).append(" = true;\n");
            }
            sb.append("        }\n\n");

            emitBuilderSetters(sb, model, builderReturnType, true, "        ");

            sb.append("        @Override\n");
            sb.append("        public ").append(configRef).append(" done() {\n");
            for (RecordModel.PostBuildHook hook : pairedBuilderHooks) {
                sb.append("            ").append(hook.declaringInterfaceQualifiedName())
                        .append('.').append(hook.methodName()).append("(this);\n");
            }
            emitRequiredChecks(sb, model, "            ");
            sb.append("            return new ").append(model.implSimpleName).append(diamond).append("(this);\n");
            sb.append("        }\n");

            sb.append("    }\n");
        }

        sb.append("}\n");
        return sb.toString();
    }

    private static void emitBuilderDefaultResolver(StringBuilder sb, ConfigModel model, String builderRef) {
        String tpDecl = model.typeParamDeclarations();
        String configRef = model.configTypeRef();
        String builderReturnType = model.builderTypeRef();

        sb.append("\n");
        sb.append("    private static final class _DefaultResolver").append(tpDecl)
                .append(" implements ").append(configRef).append(" {\n");
        sb.append("        private final ").append(builderRef).append(" _b;\n");
        for (ConfigModel.PropertyModel p : model.properties) {
            if (p.defaultKind() == ConfigModel.DefaultKind.DEFAULT_METHOD) {
                sb.append("        private ").append(p.typeSource()).append(" _v_").append(p.name()).append(";\n");
                sb.append("        private boolean _r_").append(p.name()).append(";\n");
                sb.append("        private boolean _in_").append(p.name()).append(";\n");
            }
        }
        sb.append("\n        _DefaultResolver(").append(builderRef).append(" _b) {\n");
        sb.append("            this._b = _b;\n");
        sb.append("        }\n\n");

        for (ConfigModel.PropertyModel p : model.properties) {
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
                        .append(model.configQualifiedName).append(".super.").append(p.name()).append("();\n");
                sb.append("                this._r_").append(p.name()).append(" = true;\n");
                sb.append("            }\n");
                sb.append("            return this._v_").append(p.name()).append(";\n");
            }
            sb.append("        }\n\n");
        }

        if (model.hasCloneBuilder) {
            sb.append("        @Override\n");
            sb.append("        public ").append(builderReturnType).append(" cloneBuilder() {\n");
            sb.append("            throw new UnsupportedOperationException(\"cloneBuilder() cannot be called inside a default property initializer\");\n");
            sb.append("        }\n");
        }
        sb.append("    }\n");
    }

    private static void emitPairedDefaultResolver(
            StringBuilder sb,
            ConfigModel model,
            String builderParamType) {
        String tpDecl = model.typeParamDeclarations();
        String configRef = model.configTypeRef();
        String builderReturnType = model.builderTypeRef();

        sb.append("\n");
        sb.append("    private static final class _DefaultResolver").append(tpDecl)
                .append(" implements ").append(configRef).append(" {\n");
        sb.append("        private final ").append(builderParamType).append(" _b;\n");
        for (ConfigModel.PropertyModel p : model.properties) {
            if (p.defaultKind() != ConfigModel.DefaultKind.DEFAULT_METHOD) {
                sb.append("        private final ").append(p.typeSource()).append(" _f_").append(p.name()).append(";\n");
            } else {
                sb.append("        private ").append(p.typeSource()).append(" _v_").append(p.name()).append(";\n");
                sb.append("        private boolean _r_").append(p.name()).append(";\n");
                sb.append("        private boolean _in_").append(p.name()).append(";\n");
            }
        }
        sb.append("\n        _DefaultResolver(").append(builderParamType).append(" _b");
        for (ConfigModel.PropertyModel p : model.properties) {
            if (p.defaultKind() != ConfigModel.DefaultKind.DEFAULT_METHOD) {
                sb.append(", ").append(p.typeSource()).append(" _p_").append(p.name());
            }
        }
        sb.append(") {\n");
        sb.append("            this._b = _b;\n");
        for (ConfigModel.PropertyModel p : model.properties) {
            if (p.defaultKind() != ConfigModel.DefaultKind.DEFAULT_METHOD) {
                sb.append("            this._f_").append(p.name()).append(" = _p_").append(p.name()).append(";\n");
            }
        }
        sb.append("        }\n\n");

        for (ConfigModel.PropertyModel p : model.properties) {
            sb.append("        @Override\n");
            sb.append("        public ").append(p.typeSource()).append(" ").append(p.name()).append("() {\n");
            if (p.defaultKind() != ConfigModel.DefaultKind.DEFAULT_METHOD) {
                sb.append("            return this._f_").append(p.name()).append(";\n");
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
                        .append(model.configQualifiedName).append(".super.").append(p.name()).append("();\n");
                sb.append("                this._r_").append(p.name()).append(" = true;\n");
                sb.append("            }\n");
                sb.append("            return this._v_").append(p.name()).append(";\n");
            }
            sb.append("        }\n\n");
        }

        if (model.hasCloneBuilder) {
            sb.append("        @Override\n");
            sb.append("        public ").append(builderReturnType).append(" cloneBuilder() {\n");
            sb.append("            throw new UnsupportedOperationException(\"cloneBuilder() cannot be called inside a default property initializer\");\n");
            sb.append("        }\n");
        }
        sb.append("    }\n");
    }

    private static String nonDefaultValueExpr(ConfigModel.PropertyModel p) {
        return switch (p.defaultKind()) {
            case NONE -> "_b._f_" + p.name();
            case STRING, INTEGER -> "_b._s_" + p.name() + " ? _b._f_" + p.name() + " : " + p.defaultLiteral();
            case CLASS -> "_b._s_" + p.name() + " ? _b._f_" + p.name() + " : new "
                    + p.defaultLiteral() + (p.defaultClassGeneric() ? "<>()" : "()");
            case DEFAULT_METHOD -> throw new AssertionError();
        };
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
                sb.append(indent).append("@SuppressWarnings(\"unchecked\")\n");
            }
            if (isOverride) {
                sb.append(indent).append("@Override\n");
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
            sb.append(indent).append("java.util.List<String> _missing = null;\n");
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

    private static void emitEquals(StringBuilder sb, ConfigModel model) {
        sb.append("    @Override\n");
        sb.append("    public boolean equals(Object _o) {\n");
        sb.append("        if (this == _o) {\n");
        sb.append("            return true;\n");
        sb.append("        }\n");
        sb.append("        if (!(_o instanceof ").append(model.implSimpleName).append(")) {\n");
        sb.append("            return false;\n");
        sb.append("        }\n");
        sb.append("        ").append(model.implSimpleName).append(model.wildcardTypeArgs())
                .append(" _other = (").append(model.implSimpleName).append(model.wildcardTypeArgs()).append(") _o;\n");
        if (model.properties.isEmpty()) {
            sb.append("        return true;\n");
        } else {
            sb.append("        return ");
            for (int i = 0; i < model.properties.size(); i++) {
                if (i > 0) {
                    sb.append("\n                && ");
                }
                ConfigModel.PropertyModel p = model.properties.get(i);
                String a = "this._f_" + p.name();
                String b = "_other._f_" + p.name();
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
        sb.append("    }\n\n");
    }

    private static void emitHashCode(StringBuilder sb, ConfigModel model) {
        sb.append("    @Override\n");
        sb.append("    public int hashCode() {\n");
        sb.append("        int _h = 1;\n");
        for (ConfigModel.PropertyModel p : model.properties) {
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
            sb.append("        _h = 31 * _h + ").append(elemHash).append(";\n");
        }
        sb.append("        return _h;\n");
        sb.append("    }\n\n");
    }

    private static void emitToString(StringBuilder sb, ConfigModel model) {
        String displayName = model.conventionMode ? model.implSimpleName : model.configSimpleDisplayName;
        sb.append("    @Override\n");
        sb.append("    public String toString() {\n");
        sb.append("        return \"").append(displayName).append("{");
        for (int i = 0; i < model.properties.size(); i++) {
            ConfigModel.PropertyModel p = model.properties.get(i);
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
        sb.append("    }\n");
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
