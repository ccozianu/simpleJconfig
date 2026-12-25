package me.mywiki.configurator.processor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.processing.Messager;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.TypeParameterElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.IntersectionType;
import javax.lang.model.type.PrimitiveType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.type.WildcardType;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic;

import me.mywiki.configurator.Derived;
import me.mywiki.configurator.ExcludeFromEquals;
import me.mywiki.configurator.ExcludeFromToString;
import me.mywiki.configurator.InstanceMethod;
import me.mywiki.configurator.PostBuild;
import me.mywiki.configurator.ReflectiveConfigurator;

/**
 * Shared JSR 269 shadow-namespace placement, intra-unit symbol resolution, type/annotation helpers,
 * default-value resolution, and {@code @PostBuild} validation used by {@link ModelExtractor}
 * and {@link RecordModelExtractor}.
 */
final class ProcessorSupport {

    static final String SHADOW_PREFIX = "Sjc";
    static final String DERIVED_FQCN = Derived.class.getCanonicalName();
    static final String INSTANCE_METHOD_FQCN = InstanceMethod.class.getCanonicalName();
    static final String POST_BUILD_FQCN = PostBuild.class.getCanonicalName();
    static final String EXCLUDE_FROM_TO_STRING_FQCN = ExcludeFromToString.class.getCanonicalName();
    static final String EXCLUDE_FROM_EQUALS_FQCN = ExcludeFromEquals.class.getCanonicalName();
    static final String DEFAULTS_TO_STRING_FQCN = ReflectiveConfigurator.DefaultsToString.class.getCanonicalName();
    static final String DEFAULTS_TO_INTEGER_FQCN = ReflectiveConfigurator.DefaultsToInteger.class.getCanonicalName();
    static final String DEFAULTS_TO_BOOLEAN_FQCN = ReflectiveConfigurator.DefaultsToBoolean.class.getCanonicalName();
    static final String DEFAULTS_TO_CLASS_FQCN = ReflectiveConfigurator.DefaultsToClass.class.getCanonicalName();
    static final String TRANSFORM_BY_FQCN = ReflectiveConfigurator.TransformBy.class.getCanonicalName();

    enum ObjectOverrideKind {
        NONE,
        TO_STRING,
        EQUALS,
        HASH_CODE
    }

    record InstanceMethodParam(String typeSource, String name) {
    }

    record InstanceMethodModel(
            String declaringInterfaceQualifiedName,
            String methodName,
            String returnTypeSource,
            boolean returnsVoid,
            List<ConfigModel.TypeParam> extraTypeParams,
            List<String> callTypeArgNames,
            List<InstanceMethodParam> params,
            boolean varArgs,
            List<String> thrownTypes,
            ObjectOverrideKind objectOverrideKind) {
    }

    record ValidatedInstanceMethod(
            ExecutableElement element,
            InstanceMethodModel model,
            String erasedForwardedSig) {
    }

    record ShadowContainer(String simpleName, boolean isPublic) {
    }

    record ShadowPlacement(
            TypeElement topLevel,
            String packageName,
            String shadowRootSimpleName,
            String shadowRootFqcn,
            boolean shadowRootPublic,
            List<ShadowContainer> intermediateContainers,
            String containerQualifiedName,
            Set<String> enclosingShadowSimpleNames) {
    }

    record PendingEcjHookCheck(
            String ifaceFqcn,
            String methodName,
            String fullBuilderFqcn,
            String generatedSimpleName,
            String builderSimpleName,
            String expectedBuilderDisplay,
            List<ConfigModel.TypeParam> typeParams) {
    }

    record IntraUnitSymbol(
            String simpleName,
            String qualifiedName,
            int typeParamCount) {
    }

    /**
     * Symbol table of sibling classes being generated inside the same {@code Sjc<TopLevel>} compilation unit,
     * allowing intra-unit references (e.g. {@code Cell target()}, {@code List<Cell> cells()}) to resolve in Round 1.
     */
    final class IntraUnitSymbols {
        private final String packageName;
        private final Map<String, IntraUnitSymbol> uniqueBySimpleName = new LinkedHashMap<>();
        private final Set<String> ambiguousSimpleNames = new LinkedHashSet<>();
        private final List<IntraUnitSymbol> allSymbols = new ArrayList<>();

        IntraUnitSymbols(String packageName) {
            this.packageName = packageName;
        }

        void register(String simpleName, String qualifiedName, int typeParamCount) {
            IntraUnitSymbol sym = new IntraUnitSymbol(simpleName, qualifiedName, typeParamCount);
            allSymbols.add(sym);
            if (!ambiguousSimpleNames.contains(simpleName)) {
                IntraUnitSymbol prev = uniqueBySimpleName.put(simpleName, sym);
                if (prev != null && !prev.qualifiedName().equals(qualifiedName)) {
                    uniqueBySimpleName.remove(simpleName);
                    ambiguousSimpleNames.add(simpleName);
                }
            }
        }

        IntraUnitSymbol lookupRawToken(String rawToken) {
            if (!rawToken.contains(".")) {
                return uniqueBySimpleName.get(rawToken);
            }
            IntraUnitSymbol matched = null;
            for (IntraUnitSymbol sym : allSymbols) {
                if (sym.qualifiedName().equals(rawToken) || sym.qualifiedName().endsWith("." + rawToken)) {
                    if (matched != null && !matched.qualifiedName().equals(sym.qualifiedName())) {
                        return null;
                    }
                    matched = sym;
                }
            }
            return matched;
        }

        /**
         * Attempts to format {@code type} containing {@link TypeKind#ERROR} leaves using intra-unit sibling symbols.
         * Returns {@code null} if any unresolved part is outside this compilation unit.
         */
        String resolveErrorTypeSource(TypeMirror type, Set<String> ownerTypeParams) {
            if (type == null || allSymbols.isEmpty()) {
                return null;
            }
            return switch (type.getKind()) {
                case ARRAY -> {
                    TypeMirror comp = ((ArrayType) type).getComponentType();
                    String resolvedComp = containsErrorType(comp)
                            ? resolveErrorTypeSource(comp, ownerTypeParams)
                            : formatType(comp);
                    yield resolvedComp == null ? null : resolvedComp + "[]";
                }
                case WILDCARD -> {
                    WildcardType wt = (WildcardType) type;
                    if (wt.getExtendsBound() != null) {
                        TypeMirror b = wt.getExtendsBound();
                        String rb = containsErrorType(b) ? resolveErrorTypeSource(b, ownerTypeParams) : formatType(b);
                        yield rb == null ? null : "? extends " + rb;
                    }
                    if (wt.getSuperBound() != null) {
                        TypeMirror b = wt.getSuperBound();
                        String rb = containsErrorType(b) ? resolveErrorTypeSource(b, ownerTypeParams) : formatType(b);
                        yield rb == null ? null : "? super " + rb;
                    }
                    yield "?";
                }
                case DECLARED -> {
                    DeclaredType dt = (DeclaredType) type;
                    if (dt.getEnclosingType() != null
                            && dt.getEnclosingType().getKind() != TypeKind.NONE
                            && containsErrorType(dt.getEnclosingType())) {
                        yield null;
                    }
                    TypeElement te = (TypeElement) dt.asElement();
                    List<? extends TypeMirror> args = dt.getTypeArguments();
                    StringBuilder sb = new StringBuilder();
                    TypeMirror enc = dt.getEnclosingType();
                    if (enc != null && enc.getKind() == TypeKind.DECLARED
                            && !((DeclaredType) enc).getTypeArguments().isEmpty()) {
                        sb.append(formatType(enc)).append('.').append(te.getSimpleName());
                    } else {
                        sb.append(te.getQualifiedName());
                    }
                    sb.append('<');
                    for (int i = 0; i < args.size(); i++) {
                        if (i > 0) {
                            sb.append(", ");
                        }
                        TypeMirror arg = args.get(i);
                        String ra = containsErrorType(arg) ? resolveErrorTypeSource(arg, ownerTypeParams) : formatType(arg);
                        if (ra == null) {
                            yield null;
                        }
                        sb.append(ra);
                    }
                    sb.append('>');
                    yield sb.toString();
                }
                case ERROR -> resolveErrorTokenText(stripLeadingTypeAnnotations(type.toString().trim()), ownerTypeParams);
                default -> null;
            };
        }

        private String resolveErrorTokenText(String text, Set<String> ownerTypeParams) {
            String t = stripLeadingTypeAnnotations(text);
            if (t.endsWith("[]")) {
                String elem = resolveSimpleArgToken(t.substring(0, t.length() - 2).trim(), ownerTypeParams);
                return elem == null ? null : elem + "[]";
            }
            int lt = t.indexOf('<');
            if (lt < 0) {
                IntraUnitSymbol sym = lookupRawToken(t);
                if (sym == null || sym.typeParamCount() != 0) {
                    return null;
                }
                return sym.qualifiedName();
            }
            if (!t.endsWith(">")) {
                return null;
            }
            String raw = stripLeadingTypeAnnotations(t.substring(0, lt).trim());
            List<String> argTokens = splitTopLevelTypeArgs(t.substring(lt + 1, t.length() - 1));
            if (argTokens == null) {
                return null;
            }
            final String baseQualifiedName;
            IntraUnitSymbol sym = lookupRawToken(raw);
            if (sym != null) {
                if (sym.typeParamCount() != argTokens.size()) {
                    return null;
                }
                baseQualifiedName = sym.qualifiedName();
            } else {
                TypeElement existingGeneric = resolveExistingType(raw);
                if (existingGeneric == null || existingGeneric.getTypeParameters().size() != argTokens.size()) {
                    return null;
                }
                baseQualifiedName = existingGeneric.getQualifiedName().toString();
            }
            StringBuilder sb = new StringBuilder(baseQualifiedName).append('<');
            for (int i = 0; i < argTokens.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                String resolvedArg = resolveSimpleArgToken(argTokens.get(i), ownerTypeParams);
                if (resolvedArg == null) {
                    return null;
                }
                sb.append(resolvedArg);
            }
            sb.append('>');
            return sb.toString();
        }

        private TypeElement resolveExistingType(String raw) {
            TypeElement direct = elements.getTypeElement(raw);
            if (direct != null) {
                return direct;
            }
            if (!raw.contains(".")) {
                if (!packageName.isEmpty()) {
                    TypeElement samePkg = elements.getTypeElement(packageName + "." + raw);
                    if (samePkg != null) {
                        return samePkg;
                    }
                }
                TypeElement inLang = elements.getTypeElement("java.lang." + raw);
                if (inLang != null) {
                    return inLang;
                }
                TypeElement inUtil = elements.getTypeElement("java.util." + raw);
                if (inUtil != null) {
                    return inUtil;
                }
            }
            return null;
        }

        private String resolveSimpleArgToken(String token, Set<String> ownerTypeParams) {
            String t = stripLeadingTypeAnnotations(token.trim());
            if ("?".equals(t)) {
                return "?";
            }
            if (t.startsWith("? extends ")) {
                String b = resolveSimpleArgToken(t.substring("? extends ".length()), ownerTypeParams);
                return b == null ? null : "? extends " + b;
            }
            if (t.startsWith("? super ")) {
                String b = resolveSimpleArgToken(t.substring("? super ".length()), ownerTypeParams);
                return b == null ? null : "? super " + b;
            }
            if (isPrimitiveKeyword(t)) {
                return t;
            }
            if (ownerTypeParams != null && ownerTypeParams.contains(t)) {
                return t;
            }
            if (!t.contains("<") && !t.endsWith("[]")) {
                // Consistent precedence: intra-unit sibling -> explicit FQCN -> same-package -> java.lang
                IntraUnitSymbol sibling = lookupRawToken(t);
                if (sibling != null && sibling.typeParamCount() == 0) {
                    return sibling.qualifiedName();
                }
                TypeElement existing = resolveExistingType(t);
                if (existing != null && existing.getTypeParameters().isEmpty()) {
                    return existing.getQualifiedName().toString();
                }
            }
            return resolveErrorTokenText(t, ownerTypeParams);
        }

        private static boolean isPrimitiveKeyword(String s) {
            return switch (s) {
                case "boolean", "byte", "short", "char", "int", "long", "float", "double" -> true;
                default -> false;
            };
        }

        private static String stripLeadingTypeAnnotations(String s) {
            String cur = s.trim();
            while (cur.startsWith("@") || cur.startsWith(".")) {
                if (cur.startsWith(".")) {
                    cur = cur.substring(1).trim();
                    continue;
                }
                int i = 1;
                int parens = 0;
                while (i < cur.length()) {
                    char c = cur.charAt(i);
                    if (c == '(') {
                        parens++;
                    } else if (c == ')') {
                        parens--;
                        if (parens == 0) {
                            i++;
                            break;
                        }
                    } else if (parens == 0 && Character.isWhitespace(c)) {
                        break;
                    }
                    i++;
                }
                cur = cur.substring(i).trim();
            }
            return cur;
        }
    }

    record DefaultResolution(
            ModelExtractor.Status status,
            ConfigModel.DefaultKind defaultKind,
            String defaultLiteral,
            boolean defaultClassGeneric) {
        static DefaultResolution ok(ConfigModel.DefaultKind kind, String literal, boolean generic) {
            return new DefaultResolution(ModelExtractor.Status.OK, kind, literal, generic);
        }

        static DefaultResolution deferred() {
            return new DefaultResolution(ModelExtractor.Status.DEFERRED, ConfigModel.DefaultKind.NONE, null, false);
        }

        static DefaultResolution error() {
            return new DefaultResolution(ModelExtractor.Status.ERROR, ConfigModel.DefaultKind.NONE, null, false);
        }
    }

    record TransformResolution(
            ModelExtractor.Status status,
            String transformerQualifiedName,
            boolean transformerNeedsCast) {
        static TransformResolution ok(String fqcn, boolean needsCast) {
            return new TransformResolution(ModelExtractor.Status.OK, fqcn, needsCast);
        }

        static TransformResolution deferred() {
            return new TransformResolution(ModelExtractor.Status.DEFERRED, null, false);
        }

        static TransformResolution error() {
            return new TransformResolution(ModelExtractor.Status.ERROR, null, false);
        }
    }

    final Elements elements;
    final Types types;
    final Messager messager;

    final TypeElement objectType;
    final TypeElement stringType;
    final TypeElement integerType;
    final TypeElement booleanType;
    final TypeElement functionType;

    IntraUnitSymbols createIntraUnitSymbols(String packageName) {
        return new IntraUnitSymbols(packageName);
    }

    boolean hasUnresolvedTypeParamBounds(TypeElement typeElement) {
        for (TypeParameterElement tp : typeElement.getTypeParameters()) {
            for (TypeMirror b : tp.getBounds()) {
                if (containsErrorType(b)) {
                    return true;
                }
            }
        }
        return false;
    }

    static Set<String> typeParamNameSet(List<ConfigModel.TypeParam> typeParams) {
        Set<String> names = new LinkedHashSet<>();
        for (ConfigModel.TypeParam tp : typeParams) {
            names.add(tp.name());
        }
        return names;
    }

    boolean isSameGenericElementType(
            TypeMirror actual,
            DeclaredType expectedDeclared,
            TypeElement expectedElement,
            List<ConfigModel.TypeParam> expectedTypeParams) {
        if (actual == null) {
            return false;
        }
        if (types.isSameType(actual, expectedDeclared)) {
            return true;
        }
        if (actual.getKind() != TypeKind.DECLARED) {
            return false;
        }
        DeclaredType dt = (DeclaredType) actual;
        if (!dt.asElement().equals(expectedElement)) {
            return false;
        }
        List<? extends TypeMirror> args = dt.getTypeArguments();
        if (args.size() != expectedTypeParams.size()) {
            return false;
        }
        for (int i = 0; i < args.size(); i++) {
            TypeMirror arg = args.get(i);
            if (arg.getKind() != TypeKind.TYPEVAR) {
                return false;
            }
            Element tvEl = ((TypeVariable) arg).asElement();
            if (!tvEl.getSimpleName().contentEquals(expectedTypeParams.get(i).name())
                    || !expectedElement.equals(tvEl.getEnclosingElement())) {
                return false;
            }
        }
        return true;
    }

    ProcessorSupport(Elements elements, Types types, Messager messager) {
        this.elements = elements;
        this.types = types;
        this.messager = messager;
        this.objectType = elements.getTypeElement("java.lang.Object");
        this.stringType = elements.getTypeElement("java.lang.String");
        this.integerType = elements.getTypeElement("java.lang.Integer");
        this.booleanType = elements.getTypeElement("java.lang.Boolean");
        this.functionType = elements.getTypeElement("java.util.function.Function");
    }

    /**
     * Computes the {@code Sjc<TopLevel>} shadow placement for an annotated interface, or returns {@code null}
     * after emitting a diagnostic if the interface is declared locally inside a method/constructor.
     */
    ShadowPlacement computeShadowPlacement(TypeElement iface) {
        List<TypeElement> chain = new ArrayList<>();
        Element cur = iface;
        while (cur != null && cur.getKind() != ElementKind.PACKAGE) {
            if (!(cur instanceof TypeElement te)) {
                error(iface, "Annotated interface must be a top-level or static member interface, not a local type");
                return null;
            }
            chain.add(te);
            cur = cur.getEnclosingElement();
        }
        Collections.reverse(chain);
        TypeElement topLevel = chain.get(0);
        String packageName = packageOf(topLevel);
        String shadowRootSimpleName = SHADOW_PREFIX + topLevel.getSimpleName();
        String shadowRootFqcn = qualify(packageName, shadowRootSimpleName);
        boolean shadowRootPublic = topLevel.getModifiers().contains(Modifier.PUBLIC);

        List<ShadowContainer> intermediate = new ArrayList<>();
        Set<String> enclosingShadowNames = new LinkedHashSet<>();
        enclosingShadowNames.add(shadowRootSimpleName);

        StringBuilder containerFqcn = new StringBuilder(shadowRootFqcn);
        // chain = [T_0, T_1, ..., T_{m-1}, iface]. Intermediate shadow containers mirror T_1 .. T_{m-1}.
        for (int i = 1; i < chain.size() - 1; i++) {
            TypeElement mid = chain.get(i);
            String midShadowName = SHADOW_PREFIX + mid.getSimpleName();
            boolean midPublic = mid.getModifiers().contains(Modifier.PUBLIC);
            intermediate.add(new ShadowContainer(midShadowName, midPublic));
            enclosingShadowNames.add(midShadowName);
            containerFqcn.append('.').append(midShadowName);
        }

        return new ShadowPlacement(
                topLevel,
                packageName,
                shadowRootSimpleName,
                shadowRootFqcn,
                shadowRootPublic,
                List.copyOf(intermediate),
                containerFqcn.toString(),
                Set.copyOf(enclosingShadowNames));
    }

    static String qualify(String pkg, String simpleName) {
        return pkg.isEmpty() ? simpleName : pkg + "." + simpleName;
    }

    DefaultResolution resolvePropertyDefault(
            ExecutableElement method,
            String propName,
            TypeMirror propType,
            String propTypeSource,
            boolean isDefault,
            String packageName,
            boolean finalRound) {
        AnnotationMirror defStr = findAnnotation(method, DEFAULTS_TO_STRING_FQCN);
        AnnotationMirror defInt = findAnnotation(method, DEFAULTS_TO_INTEGER_FQCN);
        AnnotationMirror defBool = findAnnotation(method, DEFAULTS_TO_BOOLEAN_FQCN);
        AnnotationMirror defCls = findAnnotation(method, DEFAULTS_TO_CLASS_FQCN);

        int annDefCount = (defStr != null ? 1 : 0)
                + (defInt != null ? 1 : 0)
                + (defBool != null ? 1 : 0)
                + (defCls != null ? 1 : 0);
        if (annDefCount > 1) {
            error(method, "Property '" + propName + "': at most one @DefaultsTo* annotation is allowed");
            return DefaultResolution.error();
        }
        if (isDefault && annDefCount > 0) {
            error(method, "Property '" + propName + "': cannot combine a default method body with @DefaultsTo*");
            return DefaultResolution.error();
        }

        if (isDefault) {
            return DefaultResolution.ok(ConfigModel.DefaultKind.DEFAULT_METHOD, null, false);
        }
        if (defStr != null) {
            if (!types.isSameType(propType, stringType.asType())) {
                error(method, "Property '" + propName + "': @DefaultsToString requires String getter, got " + formatType(propType));
                return DefaultResolution.error();
            }
            return DefaultResolution.ok(
                    ConfigModel.DefaultKind.STRING,
                    escapeStringLiteral(getStringAttribute(defStr, "val")),
                    false);
        }
        if (defInt != null) {
            if (propType.getKind() != TypeKind.INT && !types.isSameType(propType, integerType.asType())) {
                error(method, "Property '" + propName + "': @DefaultsToInteger requires int or Integer getter, got " + formatType(propType));
                return DefaultResolution.error();
            }
            return DefaultResolution.ok(
                    ConfigModel.DefaultKind.INTEGER,
                    String.valueOf(getIntAttribute(defInt, "val")),
                    false);
        }
        if (defBool != null) {
            if (propType.getKind() != TypeKind.BOOLEAN && !types.isSameType(propType, booleanType.asType())) {
                error(method, "Property '" + propName + "': @DefaultsToBoolean requires boolean or Boolean getter, got " + formatType(propType));
                return DefaultResolution.error();
            }
            return DefaultResolution.ok(
                    ConfigModel.DefaultKind.BOOLEAN,
                    String.valueOf(getBooleanAttribute(defBool, "val")),
                    false);
        }
        if (defCls != null) {
            TypeMirror clsMirror = getTypeMirrorAttribute(defCls, "val");
            if (clsMirror != null && clsMirror.getKind() == TypeKind.ERROR) {
                if (!finalRound) {
                    return DefaultResolution.deferred();
                }
                error(method, "Property '" + propName + "': unresolved @DefaultsToClass type " + clsMirror);
                return DefaultResolution.error();
            }
            if (clsMirror == null || clsMirror.getKind() != TypeKind.DECLARED) {
                error(method, "Property '" + propName + "': @DefaultsToClass requires a concrete class");
                return DefaultResolution.error();
            }
            TypeElement clsEl = (TypeElement) ((DeclaredType) clsMirror).asElement();
            if (clsEl.getKind() != ElementKind.CLASS || clsEl.getModifiers().contains(Modifier.ABSTRACT)) {
                error(method, "Property '" + propName + "': @DefaultsToClass value " + clsEl.getQualifiedName()
                        + " must be a concrete class");
                return DefaultResolution.error();
            }
            if (!hasAccessibleNoArgConstructor(clsEl, packageName)) {
                error(method, "Property '" + propName + "': @DefaultsToClass value " + clsEl.getQualifiedName()
                        + " must have an accessible no-arg constructor");
                return DefaultResolution.error();
            }
            if (!isDefaultClassCompatible(clsEl, propType, propTypeSource)) {
                error(method, "Property '" + propName + "': @DefaultsToClass value " + clsEl.getQualifiedName()
                        + " is not safely assignable to " + propTypeSource);
                return DefaultResolution.error();
            }
            return DefaultResolution.ok(
                    ConfigModel.DefaultKind.CLASS,
                    clsEl.getQualifiedName().toString(),
                    !clsEl.getTypeParameters().isEmpty());
        }
        return DefaultResolution.ok(ConfigModel.DefaultKind.NONE, null, false);
    }

    TransformResolution resolvePropertyTransform(
            ExecutableElement method,
            String propName,
            TypeMirror propType,
            String packageName,
            boolean finalRound) {
        AnnotationMirror transformMirror = findAnnotation(method, TRANSFORM_BY_FQCN);
        if (transformMirror == null) {
            return TransformResolution.ok(null, false);
        }
        TypeMirror fnMirror = getTypeMirrorAttribute(transformMirror, "_fun");
        if (fnMirror != null && fnMirror.getKind() == TypeKind.ERROR) {
            if (!finalRound) {
                return TransformResolution.deferred();
            }
            error(method, "Property '" + propName + "': unresolved @TransformBy function " + fnMirror);
            return TransformResolution.error();
        }
        if (fnMirror == null || fnMirror.getKind() != TypeKind.DECLARED) {
            return TransformResolution.ok(null, false);
        }
        TypeElement fnEl = (TypeElement) ((DeclaredType) fnMirror).asElement();
        if (fnEl.getKind() != ElementKind.CLASS || fnEl.getModifiers().contains(Modifier.ABSTRACT)) {
            error(method, "Property '" + propName + "': @TransformBy function " + fnEl.getQualifiedName()
                    + " must be a concrete class");
            return TransformResolution.error();
        }
        if (!fnEl.getTypeParameters().isEmpty()) {
            error(method, "Property '" + propName + "': @TransformBy function " + fnEl.getQualifiedName()
                    + " must not declare class-level type parameters");
            return TransformResolution.error();
        }
        if (!hasAccessibleNoArgConstructor(fnEl, packageName)) {
            error(method, "Property '" + propName + "': @TransformBy function " + fnEl.getQualifiedName()
                    + " must have an accessible no-arg constructor");
            return TransformResolution.error();
        }
        TypeMirror[] fnArgs = resolveFunctionTypeArgs(fnEl.asType());
        if (fnArgs == null) {
            error(method, "Property '" + propName + "': @TransformBy class " + fnEl.getQualifiedName()
                    + " must implement java.util.function.Function");
            return TransformResolution.error();
        }
        TypeMirror boxedProp = boxIfPrimitive(propType);
        TypeMirror inType = fnArgs[0];
        TypeMirror outType = fnArgs[1];
        if (!acceptsAsFunctionInput(boxedProp, inType)) {
            error(method, "Property '" + propName + "': @TransformBy function input " + formatType(inType)
                    + " does not accept property type " + formatType(propType));
            return TransformResolution.error();
        }
        boolean exactOut = producesAssignableOutput(outType, boxedProp);
        boolean objectOut = isUnboundedObjectOutput(outType);
        if (!exactOut && !objectOut) {
            error(method, "Property '" + propName + "': @TransformBy function output " + formatType(outType)
                    + " is not assignable to property type " + formatType(propType));
            return TransformResolution.error();
        }
        return TransformResolution.ok(fnEl.getQualifiedName().toString(), !exactOut);
    }

    /**
     * Validates all {@code @PostBuild} methods on {@code ownerElement} (both 1-arg {@code static} builder hooks
     * and 0-arg {@code default} validation hooks), handling Eclipse ECJ's Round 1 quirk on generic nested builders.
     */
    boolean validatePostBuildHooks(
            TypeElement ownerElement,
            List<ExecutableElement> postBuildCandidates,
            Set<ExecutableElement> seenPostBuildElements,
            List<RecordModel.PostBuildHook> outHooks,
            String expectedBuilderDisplay,
            String fullBuilderFqcn,
            String generatedSimpleName,
            String builderSimpleName,
            TypeElement pairedBuilderElement,
            List<ConfigModel.TypeParam> typeParams,
            boolean isEcj,
            List<PendingEcjHookCheck> pendingEcjChecks) {
        boolean ok = true;
        for (ExecutableElement hookMethod : postBuildCandidates) {
            seenPostBuildElements.add(hookMethod);
            Set<Modifier> mods = hookMethod.getModifiers();
            boolean isStatic = mods.contains(Modifier.STATIC);
            boolean isDefault = hookMethod.isDefault();
            String hName = hookMethod.getSimpleName().toString();

            if (mods.contains(Modifier.PRIVATE)) {
                error(hookMethod, "@PostBuild method '" + hName + "' must not be private");
                ok = false;
                continue;
            }
            if (!isStatic && !isDefault) {
                error(hookMethod, "@PostBuild method '" + hName + "' must be either static (taking "
                        + expectedBuilderDisplay + ") or default (0 parameters)");
                ok = false;
                continue;
            }
            TypeMirror hookRet = hookMethod.getReturnType();
            if (hookRet == null || hookRet.getKind() != TypeKind.VOID) {
                error(hookMethod, "@PostBuild method '" + hName + "' must return void");
                ok = false;
                continue;
            }

            int pCount = hookMethod.getParameters().size();
            TypeElement declaringIface = (TypeElement) hookMethod.getEnclosingElement();
            if (isStatic) {
                // Eclipse ECJ drops unresolved QualifiedParameterizedTypeReference parameters (e.g. Box.Builder<T>)
                // in Round 1, reporting pCount == 0 while preserving method type parameters. Defer validation to Round 2.
                if (isEcj
                        && pairedBuilderElement == null
                        && pCount == 0
                        && !typeParams.isEmpty()
                        && hookMethod.getTypeParameters().size() == typeParams.size()) {
                    pendingEcjChecks.add(new PendingEcjHookCheck(
                            declaringIface.getQualifiedName().toString(),
                            hName,
                            fullBuilderFqcn,
                            generatedSimpleName,
                            builderSimpleName,
                            expectedBuilderDisplay,
                            typeParams));
                    outHooks.add(new RecordModel.PostBuildHook(
                            declaringIface.getQualifiedName().toString(), hName, true));
                    continue;
                }
                if (pCount != 1) {
                    error(hookMethod, "Static @PostBuild method '" + hName + "' must take 1 parameter of type "
                            + expectedBuilderDisplay);
                    ok = false;
                    continue;
                }
                TypeMirror paramType = hookMethod.getParameters().get(0).asType();
                boolean matchesBuilder = (pairedBuilderElement != null)
                        ? matchesPairedBuilderHookParam(paramType, pairedBuilderElement, hookMethod, typeParams)
                        : matchesGeneratedBuilderType(
                                paramType, fullBuilderFqcn, generatedSimpleName, builderSimpleName,
                                ownerElement, hookMethod, typeParams);
                if (!matchesBuilder) {
                    error(hookMethod, "Static @PostBuild method '" + hName + "' parameter must be "
                            + expectedBuilderDisplay
                            + " (acts on the partially constructed builder, not the constructed object), got "
                            + formatType(paramType));
                    ok = false;
                    continue;
                }
                outHooks.add(new RecordModel.PostBuildHook(
                        declaringIface.getQualifiedName().toString(), hName, true));
            } else {
                if (pCount != 0) {
                    error(hookMethod, "Default @PostBuild method '" + hName
                            + "' must take 0 parameters (to initialize builder fields, use a static @PostBuild method taking "
                            + expectedBuilderDisplay + ")");
                    ok = false;
                    continue;
                }
                outHooks.add(new RecordModel.PostBuildHook(
                        declaringIface.getQualifiedName().toString(), hName, false));
            }
        }
        return ok;
    }

    boolean matchesPairedBuilderHookParam(
            TypeMirror paramType,
            TypeElement pairedBuilderElement,
            ExecutableElement hookMethod,
            List<ConfigModel.TypeParam> typeParams) {
        if (paramType == null || paramType.getKind() != TypeKind.DECLARED) {
            return false;
        }
        DeclaredType dt = (DeclaredType) paramType;
        if (!dt.asElement().equals(pairedBuilderElement)) {
            return false;
        }
        List<? extends TypeMirror> args = dt.getTypeArguments();
        List<? extends TypeParameterElement> expected = hookMethod.getTypeParameters();
        if (args.size() != typeParams.size() || expected.size() != typeParams.size()) {
            return false;
        }
        for (int i = 0; i < expected.size(); i++) {
            if (!types.isSameType(args.get(i), expected.get(i).asType())) {
                return false;
            }
        }
        return true;
    }

    /**
     * Collects all non-static, non-private methods on {@code iface} and its superinterfaces,
     * keying by full erased parameter signature so same-arity overloads never clobber each other
     * while subinterface overrides properly replace superinterface declarations.
     */
    List<ExecutableElement> collectInterfaceMethods(TypeElement iface) {
        Map<String, ExecutableElement> bySignature = new LinkedHashMap<>();
        collectInterfaceMethodsRecursive(iface, (DeclaredType) iface.asType(), new LinkedHashSet<>(), bySignature);
        return new ArrayList<>(bySignature.values());
    }

    private void collectInterfaceMethodsRecursive(
            TypeElement currentIface,
            DeclaredType rootType,
            Set<TypeElement> visited,
            Map<String, ExecutableElement> out) {
        if (!visited.add(currentIface)) {
            return;
        }
        for (TypeMirror superIface : currentIface.getInterfaces()) {
            if (superIface.getKind() == TypeKind.DECLARED) {
                Element el = ((DeclaredType) superIface).asElement();
                if (el instanceof TypeElement te) {
                    collectInterfaceMethodsRecursive(te, rootType, visited, out);
                }
            }
        }
        for (Element enclosed : currentIface.getEnclosedElements()) {
            if (enclosed.getKind() != ElementKind.METHOD) {
                continue;
            }
            ExecutableElement method = (ExecutableElement) enclosed;
            Set<Modifier> mods = method.getModifiers();
            if (mods.contains(Modifier.STATIC) || mods.contains(Modifier.PRIVATE)) {
                continue;
            }
            out.put(erasedSignatureKey(rootType, method), method);
        }
    }

    String erasedSignatureKey(DeclaredType rootType, ExecutableElement method) {
        StringBuilder sb = new StringBuilder(method.getSimpleName().toString()).append('(');
        try {
            ExecutableType resolved = (ExecutableType) types.asMemberOf(rootType, method);
            List<? extends TypeMirror> params = resolved.getParameterTypes();
            for (int i = 0; i < params.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                TypeMirror pt = params.get(i);
                sb.append(pt == null ? "<error>" : types.erasure(pt).toString());
            }
        } catch (IllegalArgumentException ex) {
            List<? extends VariableElement> params = method.getParameters();
            for (int i = 0; i < params.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                TypeMirror pt = params.get(i).asType();
                sb.append(pt == null ? "<error>" : types.erasure(pt).toString());
            }
        }
        sb.append(')');
        return sb.toString();
    }

    /**
     * Checks whether {@code actualType} matches a nested generated builder {@code <FullContainer>.<Class>.<Builder>}
     * either as an unresolved Round 1 {@link TypeKind#ERROR} suffix (e.g. {@code Cell.Builder},
     * {@code SjcOuter.Cell.Builder}, {@code Builder}) or as a resolved Round 2 {@link TypeKind#DECLARED} type.
     */
    boolean matchesGeneratedBuilderType(
            TypeMirror actualType,
            String fullBuilderFqcn,
            String generatedSimpleName,
            String builderSimpleName,
            TypeElement ownerElement,
            ExecutableElement methodScope,
            List<ConfigModel.TypeParam> typeParams) {
        if (actualType == null) {
            return false;
        }
        if (actualType.getKind() == TypeKind.ERROR) {
            String text = actualType.toString().trim();
            int lt = text.indexOf('<');
            String raw = lt >= 0 ? text.substring(0, lt).trim() : text;
            String nestedPair = generatedSimpleName + "." + builderSimpleName;
            boolean nameMatches = raw.equals(builderSimpleName)
                    || raw.equals(nestedPair)
                    || raw.equals(fullBuilderFqcn)
                    || fullBuilderFqcn.endsWith("." + raw);
            // Reject legacy flat names like "CellBuilder" when nested "Cell.Builder" is expected
            if (!nameMatches) {
                return false;
            }
            if (!raw.equals(builderSimpleName) && !raw.endsWith("." + builderSimpleName)) {
                return false;
            }
            if (typeParams.isEmpty()) {
                return lt < 0;
            }
            if (lt < 0 || !text.endsWith(">")) {
                return false;
            }
            List<String> parts = splitTopLevelTypeArgs(text.substring(lt + 1, text.length() - 1));
            if (parts == null || parts.size() != typeParams.size()) {
                return false;
            }
            if (methodScope != null && methodScope.getModifiers().contains(Modifier.STATIC)) {
                List<? extends TypeParameterElement> mParams = methodScope.getTypeParameters();
                if (mParams.size() != typeParams.size()) {
                    return false;
                }
                for (int i = 0; i < mParams.size(); i++) {
                    if (!parts.get(i).equals(mParams.get(i).getSimpleName().toString())) {
                        return false;
                    }
                }
                return true;
            }
            for (int i = 0; i < typeParams.size(); i++) {
                if (!parts.get(i).equals(typeParams.get(i).name())) {
                    return false;
                }
            }
            return true;
        }
        if (actualType.getKind() == TypeKind.DECLARED) {
            DeclaredType dt = (DeclaredType) actualType;
            if (dt.asElement() instanceof TypeElement te) {
                if (!te.getQualifiedName().contentEquals(fullBuilderFqcn)) {
                    return false;
                }
                List<? extends TypeMirror> args = dt.getTypeArguments();
                List<? extends TypeParameterElement> expected =
                        (methodScope != null && methodScope.getModifiers().contains(Modifier.STATIC))
                                ? methodScope.getTypeParameters()
                                : ownerElement.getTypeParameters();
                if (args.size() != typeParams.size() || expected.size() != typeParams.size()) {
                    return false;
                }
                for (int i = 0; i < expected.size(); i++) {
                    if (!types.isSameType(args.get(i), expected.get(i).asType())) {
                        return false;
                    }
                }
                return true;
            }
        }
        return false;
    }

    static List<String> splitTopLevelTypeArgs(String inner) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < inner.length(); i++) {
            char c = inner.charAt(i);
            if (c == '<') {
                depth++;
            } else if (c == '>') {
                depth--;
                if (depth < 0) {
                    return null;
                }
            } else if (c == ',' && depth == 0) {
                String seg = inner.substring(start, i).trim();
                if (seg.isEmpty()) {
                    return null;
                }
                out.add(seg);
                start = i + 1;
            }
        }
        if (depth != 0) {
            return null;
        }
        String tail = inner.substring(start).trim();
        if (tail.isEmpty()) {
            return null;
        }
        out.add(tail);
        return out;
    }

    boolean isDefaultClassCompatible(TypeElement clsEl, TypeMirror propType, String propTypeSource) {
        if (containsErrorType(propType)) {
            if (propTypeSource == null) {
                return false;
            }
            int lt = propTypeSource.indexOf('<');
            String rawTargetName = lt >= 0 ? propTypeSource.substring(0, lt).trim() : propTypeSource.trim();
            TypeElement rawTarget = elements.getTypeElement(rawTargetName);
            if (rawTarget == null) {
                return false;
            }
            if (!clsEl.getTypeParameters().isEmpty()) {
                if (lt < 0 || !propTypeSource.endsWith(">")) {
                    return false;
                }
                List<String> args = splitTopLevelTypeArgs(propTypeSource.substring(lt + 1, propTypeSource.length() - 1));
                if (args == null || clsEl.getTypeParameters().size() != args.size()) {
                    return false;
                }
            }
            return types.isAssignable(types.erasure(clsEl.asType()), types.erasure(rawTarget.asType()));
        }
        if (clsEl.getTypeParameters().isEmpty()) {
            return types.isAssignable(clsEl.asType(), propType);
        }
        if (propType.getKind() != TypeKind.DECLARED) {
            return false;
        }
        DeclaredType propDt = (DeclaredType) propType;
        List<? extends TypeMirror> propArgs = propDt.getTypeArguments();
        if (clsEl.getTypeParameters().size() != propArgs.size()) {
            return false;
        }
        try {
            DeclaredType instantiated = types.getDeclaredType(clsEl, propArgs.toArray(TypeMirror[]::new));
            return types.isAssignable(instantiated, propType);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    boolean acceptsAsFunctionInput(TypeMirror boxedProp, TypeMirror inType) {
        if (inType.getKind() == TypeKind.WILDCARD) {
            WildcardType wt = (WildcardType) inType;
            return wt.getSuperBound() != null && types.isAssignable(boxedProp, wt.getSuperBound());
        }
        return types.isAssignable(boxedProp, inType);
    }

    boolean producesAssignableOutput(TypeMirror outType, TypeMirror boxedProp) {
        if (outType.getKind() == TypeKind.WILDCARD) {
            WildcardType wt = (WildcardType) outType;
            TypeMirror bound = wt.getExtendsBound() != null ? wt.getExtendsBound() : objectType.asType();
            return types.isAssignable(bound, boxedProp);
        }
        return types.isAssignable(outType, boxedProp);
    }

    boolean isUnboundedObjectOutput(TypeMirror outType) {
        if (outType.getKind() == TypeKind.WILDCARD) {
            WildcardType wt = (WildcardType) outType;
            TypeMirror bound = wt.getExtendsBound();
            return bound == null || types.isSameType(bound, objectType.asType());
        }
        return types.isSameType(outType, objectType.asType());
    }

    boolean containsErrorType(TypeMirror type) {
        if (type == null) {
            return true;
        }
        return switch (type.getKind()) {
            case ERROR -> true;
            case ARRAY -> containsErrorType(((ArrayType) type).getComponentType());
            case DECLARED -> {
                DeclaredType dt = (DeclaredType) type;
                if (dt.getEnclosingType() != null
                        && dt.getEnclosingType().getKind() != TypeKind.NONE
                        && containsErrorType(dt.getEnclosingType())) {
                    yield true;
                }
                for (TypeMirror arg : dt.getTypeArguments()) {
                    if (containsErrorType(arg)) {
                        yield true;
                    }
                }
                yield false;
            }
            case WILDCARD -> {
                WildcardType wt = (WildcardType) type;
                yield (wt.getExtendsBound() != null && containsErrorType(wt.getExtendsBound()))
                        || (wt.getSuperBound() != null && containsErrorType(wt.getSuperBound()));
            }
            default -> false;
        };
    }

    boolean isObjectContractMethod(ExecutableElement m) {
        String name = m.getSimpleName().toString();
        int params = m.getParameters().size();
        if (name.equals("toString") && params == 0) {
            return true;
        }
        if (name.equals("hashCode") && params == 0) {
            return true;
        }
        if (name.equals("equals") && params == 1) {
            TypeMirror p0 = m.getParameters().get(0).asType();
            return p0 != null && types.isSameType(p0, objectType.asType());
        }
        return false;
    }

    List<ConfigModel.TypeParam> extractTypeParams(TypeElement typeElement) {
        List<ConfigModel.TypeParam> result = new ArrayList<>();
        for (TypeParameterElement tp : typeElement.getTypeParameters()) {
            String name = tp.getSimpleName().toString();
            List<TypeMirror> nonObjectBounds = new ArrayList<>();
            for (TypeMirror b : tp.getBounds()) {
                if (!types.isSameType(b, objectType.asType())) {
                    nonObjectBounds.add(b);
                }
            }
            StringBuilder decl = new StringBuilder(name);
            if (!nonObjectBounds.isEmpty()) {
                decl.append(" extends ");
                for (int i = 0; i < nonObjectBounds.size(); i++) {
                    if (i > 0) {
                        decl.append(" & ");
                    }
                    decl.append(formatType(nonObjectBounds.get(i)));
                }
            }
            result.add(new ConfigModel.TypeParam(name, decl.toString()));
        }
        return result;
    }

    TypeMirror[] resolveFunctionTypeArgs(TypeMirror type) {
        if (type.getKind() != TypeKind.DECLARED) {
            return null;
        }
        DeclaredType dt = (DeclaredType) type;
        if (dt.asElement().equals(functionType)) {
            List<? extends TypeMirror> args = dt.getTypeArguments();
            if (args.size() == 2) {
                return new TypeMirror[] {args.get(0), args.get(1)};
            }
            return new TypeMirror[] {objectType.asType(), objectType.asType()};
        }
        for (TypeMirror sup : types.directSupertypes(type)) {
            TypeMirror[] found = resolveFunctionTypeArgs(sup);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    TypeMirror boxIfPrimitive(TypeMirror type) {
        if (type.getKind().isPrimitive()) {
            return types.boxedClass((PrimitiveType) type).asType();
        }
        return type;
    }

    boolean hasAccessibleNoArgConstructor(TypeElement cls, String callerPackage) {
        if (cls.getEnclosingElement().getKind() != ElementKind.PACKAGE
                && !cls.getModifiers().contains(Modifier.STATIC)) {
            return false;
        }
        if (!isAccessibleFromPackage(cls, callerPackage)) {
            return false;
        }
        String clsPkg = packageOf(cls);
        boolean samePkg = clsPkg.equals(callerPackage);
        for (Element enclosed : cls.getEnclosedElements()) {
            if (enclosed.getKind() == ElementKind.CONSTRUCTOR) {
                ExecutableElement ctor = (ExecutableElement) enclosed;
                if (ctor.getParameters().isEmpty()) {
                    Set<Modifier> mods = ctor.getModifiers();
                    if (mods.contains(Modifier.PUBLIC) || (!mods.contains(Modifier.PRIVATE) && samePkg)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    String packageOf(TypeElement type) {
        var pkg = elements.getPackageOf(type);
        return pkg.isUnnamed() ? "" : pkg.getQualifiedName().toString();
    }

    boolean isAccessibleFromPackage(TypeElement type) {
        return isAccessibleFromPackage(type, packageOf(type));
    }

    boolean isAccessibleFromPackage(TypeElement type, String callerPackage) {
        boolean samePkg = packageOf(type).equals(callerPackage);
        Element current = type;
        while (current instanceof TypeElement te) {
            Set<Modifier> mods = te.getModifiers();
            if (mods.contains(Modifier.PRIVATE)) {
                return false;
            }
            if (!samePkg && !mods.contains(Modifier.PUBLIC)) {
                return false;
            }
            current = te.getEnclosingElement();
        }
        return true;
    }

    boolean isEffectivelyPublic(TypeElement type) {
        Element current = type;
        while (current instanceof TypeElement te) {
            if (!te.getModifiers().contains(Modifier.PUBLIC)) {
                return false;
            }
            current = te.getEnclosingElement();
        }
        return true;
    }

    AnnotationMirror findAnnotation(Element element, String fqcn) {
        for (AnnotationMirror am : element.getAnnotationMirrors()) {
            if (am.getAnnotationType().asElement() instanceof TypeElement annEl
                    && annEl.getQualifiedName().contentEquals(fqcn)) {
                return am;
            }
        }
        return null;
    }

    AnnotationValue findAttributeValue(AnnotationMirror mirror, String name) {
        if (mirror == null) {
            return null;
        }
        for (Map.Entry<? extends ExecutableElement, ? extends AnnotationValue> entry
                : elements.getElementValuesWithDefaults(mirror).entrySet()) {
            if (entry.getKey().getSimpleName().contentEquals(name)) {
                return entry.getValue();
            }
        }
        return null;
    }

    TypeMirror getTypeMirrorAttribute(AnnotationMirror mirror, String name) {
        AnnotationValue av = findAttributeValue(mirror, name);
        return (av != null && av.getValue() instanceof TypeMirror tm) ? tm : null;
    }

    String getStringAttribute(AnnotationMirror mirror, String name) {
        AnnotationValue av = findAttributeValue(mirror, name);
        return (av != null && av.getValue() instanceof String s) ? s : null;
    }

    int getIntAttribute(AnnotationMirror mirror, String name) {
        AnnotationValue av = findAttributeValue(mirror, name);
        return (av != null && av.getValue() instanceof Integer i) ? i : 0;
    }

    boolean getBooleanAttribute(AnnotationMirror mirror, String name) {
        AnnotationValue av = findAttributeValue(mirror, name);
        return av != null && av.getValue() instanceof Boolean b && b;
    }

    boolean isVoidType(TypeMirror mirror) {
        if (mirror.getKind() == TypeKind.VOID) {
            return true;
        }
        if (mirror.getKind() == TypeKind.DECLARED
                && ((DeclaredType) mirror).asElement() instanceof TypeElement te) {
            return te.getQualifiedName().contentEquals("java.lang.Void");
        }
        return false;
    }

    static String formatType(TypeMirror type) {
        if (type == null) {
            return "<unresolved>";
        }
        return switch (type.getKind()) {
            case BOOLEAN -> "boolean";
            case BYTE -> "byte";
            case SHORT -> "short";
            case INT -> "int";
            case LONG -> "long";
            case CHAR -> "char";
            case FLOAT -> "float";
            case DOUBLE -> "double";
            case VOID -> "void";
            case ARRAY -> formatType(((ArrayType) type).getComponentType()) + "[]";
            case TYPEVAR -> ((TypeVariable) type).asElement().getSimpleName().toString();
            case WILDCARD -> {
                WildcardType wt = (WildcardType) type;
                if (wt.getExtendsBound() != null) {
                    yield "? extends " + formatType(wt.getExtendsBound());
                }
                if (wt.getSuperBound() != null) {
                    yield "? super " + formatType(wt.getSuperBound());
                }
                yield "?";
            }
            case INTERSECTION -> {
                IntersectionType it = (IntersectionType) type;
                StringBuilder sb = new StringBuilder();
                List<? extends TypeMirror> bounds = it.getBounds();
                for (int i = 0; i < bounds.size(); i++) {
                    if (i > 0) {
                        sb.append(" & ");
                    }
                    sb.append(formatType(bounds.get(i)));
                }
                yield sb.toString();
            }
            case DECLARED -> {
                DeclaredType dt = (DeclaredType) type;
                TypeElement te = (TypeElement) dt.asElement();
                StringBuilder sb = new StringBuilder();
                TypeMirror enclosing = dt.getEnclosingType();
                if (enclosing != null && enclosing.getKind() == TypeKind.DECLARED
                        && !((DeclaredType) enclosing).getTypeArguments().isEmpty()) {
                    sb.append(formatType(enclosing)).append('.').append(te.getSimpleName());
                } else {
                    sb.append(te.getQualifiedName());
                }
                List<? extends TypeMirror> args = dt.getTypeArguments();
                if (!args.isEmpty()) {
                    sb.append('<');
                    for (int i = 0; i < args.size(); i++) {
                        if (i > 0) {
                            sb.append(", ");
                        }
                        sb.append(formatType(args.get(i)));
                    }
                    sb.append('>');
                }
                yield sb.toString();
            }
            default -> type.toString();
        };
    }

    static String formatTypeArgs(List<ConfigModel.TypeParam> typeParams) {
        if (typeParams.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("<");
        for (int i = 0; i < typeParams.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(typeParams.get(i).name());
        }
        sb.append('>');
        return sb.toString();
    }

    static String escapeStringLiteral(String value) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20 || c == 0x7f) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    static String deriveConventionClassName(String ifaceSimpleName) {
        if (ifaceSimpleName == null || ifaceSimpleName.length() < 2 || "IRO".equals(ifaceSimpleName)) {
            return null;
        }
        if (ifaceSimpleName.charAt(0) != 'I' || !Character.isUpperCase(ifaceSimpleName.charAt(1))) {
            return null;
        }
        String candidate = (ifaceSimpleName.length() > 3 && ifaceSimpleName.endsWith("RO"))
                ? ifaceSimpleName.substring(1, ifaceSimpleName.length() - 2)
                : ifaceSimpleName.substring(1);
        if (!SourceVersion.isIdentifier(candidate) || SourceVersion.isKeyword(candidate)) {
            return null;
        }
        return candidate;
    }

    static boolean isNullableProperty(ExecutableElement method, TypeMirror propType) {
        for (AnnotationMirror am : method.getAnnotationMirrors()) {
            Element el = am.getAnnotationType().asElement();
            if (el != null && "Nullable".equals(el.getSimpleName().toString())) {
                return true;
            }
        }
        if (propType != null) {
            for (AnnotationMirror am : propType.getAnnotationMirrors()) {
                Element el = am.getAnnotationType().asElement();
                if (el != null && "Nullable".equals(el.getSimpleName().toString())) {
                    return true;
                }
            }
        }
        return false;
    }

    static String isSetMethodName(String propName) {
        return "is" + Character.toUpperCase(propName.charAt(0)) + propName.substring(1) + "Set";
    }

    List<ExecutableElement> collectPostBuildMethods(
            TypeElement iface,
            Map<TypeElement, List<ExecutableElement>> roundPostBuildIndex) {
        return collectAnnotatedMethods(iface, POST_BUILD_FQCN, roundPostBuildIndex);
    }

    List<ExecutableElement> collectInstanceMethods(
            TypeElement iface,
            Map<TypeElement, List<ExecutableElement>> roundInstanceMethodIndex) {
        return collectAnnotatedMethods(iface, INSTANCE_METHOD_FQCN, roundInstanceMethodIndex);
    }

    private List<ExecutableElement> collectAnnotatedMethods(
            TypeElement iface,
            String annFqcn,
            Map<TypeElement, List<ExecutableElement>> roundIndex) {
        Set<ExecutableElement> out = new LinkedHashSet<>();
        collectAnnotatedMethodsRecursive(iface, annFqcn, new LinkedHashSet<>(), roundIndex, out);
        return new ArrayList<>(out);
    }

    private void collectAnnotatedMethodsRecursive(
            TypeElement currentIface,
            String annFqcn,
            Set<TypeElement> visited,
            Map<TypeElement, List<ExecutableElement>> roundIndex,
            Set<ExecutableElement> out) {
        if (!visited.add(currentIface)) {
            return;
        }
        for (TypeMirror superIface : currentIface.getInterfaces()) {
            if (superIface.getKind() == TypeKind.DECLARED
                    && ((DeclaredType) superIface).asElement() instanceof TypeElement te) {
                collectAnnotatedMethodsRecursive(te, annFqcn, visited, roundIndex, out);
            }
        }
        for (Element enclosed : currentIface.getEnclosedElements()) {
            if (enclosed.getKind() == ElementKind.METHOD) {
                ExecutableElement method = (ExecutableElement) enclosed;
                if (findAnnotation(method, annFqcn) != null) {
                    out.add(method);
                }
            }
        }
        if (roundIndex != null) {
            List<ExecutableElement> fromRound = roundIndex.get(currentIface);
            if (fromRound != null) {
                out.addAll(fromRound);
            }
        }
    }

    /**
     * Checks whether {@code actualType} matches the generated class {@code <FullContainer>.<Class>}
     * either as an unresolved Round 1 {@link TypeKind#ERROR} suffix (e.g. {@code Cell}, {@code SjcFoo.Cell})
     * or as a resolved Round 2 {@link TypeKind#DECLARED} type, binding leading method type parameters.
     */
    boolean matchesGeneratedClassType(
            TypeMirror actualType,
            String fullClassFqcn,
            String generatedSimpleName,
            ExecutableElement methodScope,
            List<ConfigModel.TypeParam> typeParams) {
        if (actualType == null) {
            return false;
        }
        List<? extends TypeParameterElement> mParams = methodScope.getTypeParameters();
        if (actualType.getKind() == TypeKind.ERROR) {
            String text = IntraUnitSymbols.stripLeadingTypeAnnotations(actualType.toString().trim());
            int lt = text.indexOf('<');
            String raw = lt >= 0 ? text.substring(0, lt).trim() : text;
            boolean nameMatches = raw.equals(generatedSimpleName)
                    || raw.equals(fullClassFqcn)
                    || (fullClassFqcn.endsWith("." + raw) && raw.endsWith("." + generatedSimpleName));
            if (!nameMatches) {
                return false;
            }
            if (typeParams.isEmpty()) {
                return lt < 0;
            }
            if (lt < 0 || !text.endsWith(">")) {
                return false;
            }
            List<String> parts = splitTopLevelTypeArgs(text.substring(lt + 1, text.length() - 1));
            if (parts == null || parts.size() != typeParams.size() || mParams.size() < typeParams.size()) {
                return false;
            }
            for (int i = 0; i < typeParams.size(); i++) {
                String expectedName = typeParams.get(i).name();
                if (!parts.get(i).equals(expectedName)
                        || !mParams.get(i).getSimpleName().contentEquals(expectedName)) {
                    return false;
                }
            }
            return true;
        }
        if (actualType.getKind() == TypeKind.DECLARED) {
            DeclaredType dt = (DeclaredType) actualType;
            if (dt.asElement() instanceof TypeElement te) {
                if (!te.getQualifiedName().contentEquals(fullClassFqcn)) {
                    return false;
                }
                List<? extends TypeMirror> args = dt.getTypeArguments();
                if (args.size() != typeParams.size() || mParams.size() < typeParams.size()) {
                    return false;
                }
                for (int i = 0; i < typeParams.size(); i++) {
                    if (!types.isSameType(args.get(i), mParams.get(i).asType())) {
                        return false;
                    }
                }
                return true;
            }
        }
        return false;
    }

    /**
     * Validates all {@code @InstanceMethod} methods declared on {@code ownerElement} (or superinterfaces)
     * and converts them into forwarding {@link ValidatedInstanceMethod} descriptors.
     */
    ModelExtractor.Status validateInstanceMethods(
            TypeElement ownerElement,
            List<ExecutableElement> candidates,
            Set<ExecutableElement> seenElements,
            List<ValidatedInstanceMethod> outMethods,
            String expectedClassDisplay,
            String fullClassFqcn,
            String generatedSimpleName,
            List<ConfigModel.TypeParam> typeParams,
            IntraUnitSymbols intraSymbols,
            boolean isEcj,
            boolean finalRound) {
        boolean hasErrors = false;
        Set<String> seenSigs = new LinkedHashSet<>();
        Set<String> ownerTypeParamNames = typeParamNameSet(typeParams);

        for (ExecutableElement method : candidates) {
            seenElements.add(method);
            Set<Modifier> mods = method.getModifiers();
            String mName = method.getSimpleName().toString();

            if (mods.contains(Modifier.PRIVATE)) {
                error(method, "@InstanceMethod '" + mName + "' must not be private");
                hasErrors = true;
                continue;
            }
            if (!mods.contains(Modifier.STATIC)) {
                error(method, "@InstanceMethod '" + mName + "' must be static");
                hasErrors = true;
                continue;
            }

            String conflictAnn = findConflictingInstanceMethodAnnotation(method);
            if (conflictAnn != null) {
                error(method, "@InstanceMethod '" + mName + "' cannot be combined with " + conflictAnn);
                hasErrors = true;
                continue;
            }

            List<? extends TypeParameterElement> mTypeParams = method.getTypeParameters();
            if (mTypeParams.size() < typeParams.size()) {
                error(method, "@InstanceMethod '" + mName + "' must declare leading type parameters matching "
                        + expectedClassDisplay);
                hasErrors = true;
                continue;
            }
            boolean leadingParamsMatch = true;
            for (int i = 0; i < typeParams.size(); i++) {
                String expectedName = typeParams.get(i).name();
                if (!mTypeParams.get(i).getSimpleName().contentEquals(expectedName)) {
                    error(method, "@InstanceMethod '" + mName + "' leading type parameter #" + (i + 1)
                            + " must be '" + expectedName + "' to match " + expectedClassDisplay
                            + ", got '" + mTypeParams.get(i).getSimpleName() + "'");
                    leadingParamsMatch = false;
                }
            }
            if (!leadingParamsMatch) {
                hasErrors = true;
                continue;
            }

            List<String> callTypeArgNames = new ArrayList<>(mTypeParams.size());
            Set<String> typeParamScope = new LinkedHashSet<>(ownerTypeParamNames);
            for (TypeParameterElement tp : mTypeParams) {
                String name = tp.getSimpleName().toString();
                callTypeArgNames.add(name);
                typeParamScope.add(name);
            }

            List<ConfigModel.TypeParam> extraTypeParams = new ArrayList<>();
            boolean extraTpError = false;
            for (int i = typeParams.size(); i < mTypeParams.size(); i++) {
                TypeParameterElement tp = mTypeParams.get(i);
                String name = tp.getSimpleName().toString();
                StringBuilder decl = new StringBuilder(name);
                List<String> nonObjectBounds = new ArrayList<>();
                for (TypeMirror b : tp.getBounds()) {
                    if (containsErrorType(b)) {
                        String resolved = intraSymbols != null
                                ? intraSymbols.resolveErrorTypeSource(b, typeParamScope)
                                : null;
                        if (resolved == null) {
                            if (!finalRound) {
                                return ModelExtractor.Status.DEFERRED;
                            }
                            error(method, "@InstanceMethod '" + mName + "' has unresolved type parameter bound: "
                                    + formatType(b));
                            extraTpError = true;
                            break;
                        }
                        nonObjectBounds.add(resolved);
                    } else if (!types.isSameType(b, objectType.asType())) {
                        nonObjectBounds.add(formatType(b));
                    }
                }
                if (extraTpError) {
                    break;
                }
                if (!nonObjectBounds.isEmpty()) {
                    decl.append(" extends ");
                    for (int j = 0; j < nonObjectBounds.size(); j++) {
                        if (j > 0) {
                            decl.append(" & ");
                        }
                        decl.append(nonObjectBounds.get(j));
                    }
                }
                extraTypeParams.add(new ConfigModel.TypeParam(name, decl.toString()));
            }
            if (extraTpError) {
                hasErrors = true;
                continue;
            }

            List<? extends VariableElement> params = method.getParameters();
            if (params.isEmpty()) {
                if (isEcj && !typeParams.isEmpty() && mTypeParams.size() >= typeParams.size()) {
                    error(method, "@InstanceMethod '" + mName + "' has no visible parameters in Round 1 "
                            + "(Eclipse ECJ drops parameter lists containing unresolved qualified parameterized types; "
                            + "use 'import static' on the Sjc<TopLevel> class and write unqualified '"
                            + expectedClassDisplay + "')");
                } else {
                    error(method, "@InstanceMethod '" + mName
                            + "' must take at least 1 parameter (first parameter must be "
                            + expectedClassDisplay + ")");
                }
                hasErrors = true;
                continue;
            }
            boolean isVarArgs = method.isVarArgs();
            if (isVarArgs && params.size() == 1) {
                error(method, "@InstanceMethod '" + mName + "' first parameter (self) must be "
                        + expectedClassDisplay + ", not varargs");
                hasErrors = true;
                continue;
            }
            TypeMirror selfType = params.get(0).asType();
            if (!matchesGeneratedClassType(selfType, fullClassFqcn, generatedSimpleName, method, typeParams)) {
                error(method, "@InstanceMethod '" + mName + "' first parameter must be "
                        + expectedClassDisplay + ", got " + formatType(selfType));
                hasErrors = true;
                continue;
            }

            TypeMirror retType = method.getReturnType();
            boolean returnsVoid = retType != null && retType.getKind() == TypeKind.VOID;
            String returnTypeSource;
            if (returnsVoid) {
                returnTypeSource = "void";
            } else {
                returnTypeSource = resolveTypeSource(retType, typeParamScope, intraSymbols);
                if (returnTypeSource == null) {
                    if (!finalRound) {
                        return ModelExtractor.Status.DEFERRED;
                    }
                    error(method, "@InstanceMethod '" + mName + "' has unresolved return type: " + formatType(retType));
                    hasErrors = true;
                    continue;
                }
            }

            List<InstanceMethodParam> forwardedParams = new ArrayList<>(params.size() - 1);
            StringBuilder sigBuilder = new StringBuilder(mName).append('(');
            boolean paramError = false;
            for (int i = 1; i < params.size(); i++) {
                VariableElement ve = params.get(i);
                TypeMirror pt = ve.asType();
                boolean varArgHere = isVarArgs && i == params.size() - 1;
                String paramSource;
                String erasedSource;
                if (varArgHere && pt.getKind() == TypeKind.ARRAY) {
                    TypeMirror comp = ((ArrayType) pt).getComponentType();
                    String compSource = resolveTypeSource(comp, typeParamScope, intraSymbols);
                    if (compSource == null) {
                        if (!finalRound) {
                            return ModelExtractor.Status.DEFERRED;
                        }
                        error(method, "@InstanceMethod '" + mName + "' has unresolved parameter type: " + formatType(pt));
                        paramError = true;
                        break;
                    }
                    paramSource = compSource + "...";
                    erasedSource = containsErrorType(comp)
                            ? eraseSourceType(compSource) + "[]"
                            : types.erasure(pt).toString();
                } else {
                    String resolved = resolveTypeSource(pt, typeParamScope, intraSymbols);
                    if (resolved == null) {
                        if (!finalRound) {
                            return ModelExtractor.Status.DEFERRED;
                        }
                        error(method, "@InstanceMethod '" + mName + "' has unresolved parameter type: " + formatType(pt));
                        paramError = true;
                        break;
                    }
                    if (varArgHere && resolved.endsWith("[]")) {
                        paramSource = resolved.substring(0, resolved.length() - 2) + "...";
                    } else {
                        paramSource = resolved;
                    }
                    erasedSource = containsErrorType(pt)
                            ? eraseSourceType(resolved)
                            : types.erasure(pt).toString();
                }
                if (i > 1) {
                    sigBuilder.append(',');
                }
                sigBuilder.append(erasedSource);
                forwardedParams.add(new InstanceMethodParam(paramSource, ve.getSimpleName().toString()));
            }
            if (paramError) {
                hasErrors = true;
                continue;
            }
            sigBuilder.append(')');
            String erasedForwardedSig = sigBuilder.toString();

            List<String> thrownTypes = new ArrayList<>();
            boolean thrownError = false;
            for (TypeMirror tt : method.getThrownTypes()) {
                String resolved = resolveTypeSource(tt, typeParamScope, intraSymbols);
                if (resolved == null) {
                    if (!finalRound) {
                        return ModelExtractor.Status.DEFERRED;
                    }
                    error(method, "@InstanceMethod '" + mName + "' has unresolved throws type: " + formatType(tt));
                    thrownError = true;
                    break;
                }
                thrownTypes.add(resolved);
            }
            if (thrownError) {
                hasErrors = true;
                continue;
            }

            ObjectOverrideKind overrideKind = ObjectOverrideKind.NONE;
            if (mName.equals("toString") && forwardedParams.isEmpty() && !isVarArgs) {
                if (!"java.lang.String".equals(returnTypeSource)) {
                    error(method, "@InstanceMethod 'toString' must return java.lang.String to override Object.toString()");
                    hasErrors = true;
                    continue;
                }
                overrideKind = ObjectOverrideKind.TO_STRING;
            } else if (mName.equals("hashCode") && forwardedParams.isEmpty() && !isVarArgs) {
                if (!"int".equals(returnTypeSource)) {
                    error(method, "@InstanceMethod 'hashCode' must return int to override Object.hashCode()");
                    hasErrors = true;
                    continue;
                }
                overrideKind = ObjectOverrideKind.HASH_CODE;
            } else if (mName.equals("equals")
                    && forwardedParams.size() == 1
                    && !isVarArgs
                    && "java.lang.Object".equals(forwardedParams.get(0).typeSource())) {
                if (!"boolean".equals(returnTypeSource)) {
                    error(method, "@InstanceMethod 'equals' must return boolean to override Object.equals(Object)");
                    hasErrors = true;
                    continue;
                }
                overrideKind = ObjectOverrideKind.EQUALS;
            }

            if (!seenSigs.add(erasedForwardedSig)) {
                error(method, "Duplicate @InstanceMethod signature '" + erasedForwardedSig + "' on "
                        + ownerElement.getSimpleName());
                hasErrors = true;
                continue;
            }

            TypeElement declaringIface = (TypeElement) method.getEnclosingElement();
            outMethods.add(new ValidatedInstanceMethod(
                    method,
                    new InstanceMethodModel(
                            declaringIface.getQualifiedName().toString(),
                            mName,
                            returnTypeSource,
                            returnsVoid,
                            extraTypeParams,
                            callTypeArgNames,
                            forwardedParams,
                            isVarArgs,
                            thrownTypes,
                            overrideKind),
                    erasedForwardedSig));
        }

        return hasErrors ? ModelExtractor.Status.ERROR : ModelExtractor.Status.OK;
    }

    boolean validateInstanceMethodCollisions(
            List<ValidatedInstanceMethod> methods,
            Map<String, String> existingMemberSigs) {
        boolean ok = true;
        for (ValidatedInstanceMethod vm : methods) {
            if (vm.model().objectOverrideKind() != ObjectOverrideKind.NONE) {
                continue;
            }
            String conflict = existingMemberSigs.get(vm.erasedForwardedSig());
            if (conflict != null) {
                error(vm.element(), "@InstanceMethod '" + vm.erasedForwardedSig()
                        + "' collides with " + conflict);
                ok = false;
            }
        }
        return ok;
    }

    static List<InstanceMethodModel> unwrapInstanceMethods(List<ValidatedInstanceMethod> validated) {
        List<InstanceMethodModel> out = new ArrayList<>(validated.size());
        for (ValidatedInstanceMethod vm : validated) {
            out.add(vm.model());
        }
        return out;
    }

    static boolean hasObjectOverride(List<InstanceMethodModel> methods, ObjectOverrideKind kind) {
        for (InstanceMethodModel im : methods) {
            if (im.objectOverrideKind() == kind) {
                return true;
            }
        }
        return false;
    }

    static void emitInstanceMethods(StringBuilder sb, List<InstanceMethodModel> instanceMethods, String indent) {
        for (InstanceMethodModel im : instanceMethods) {
            if (im.objectOverrideKind() != ObjectOverrideKind.NONE) {
                sb.append(indent).append("@java.lang.Override\n");
            }
            sb.append(indent).append("public ");
            if (!im.extraTypeParams().isEmpty()) {
                sb.append('<');
                for (int i = 0; i < im.extraTypeParams().size(); i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    sb.append(im.extraTypeParams().get(i).declaration());
                }
                sb.append("> ");
            }
            sb.append(im.returnTypeSource()).append(' ').append(im.methodName()).append('(');
            for (int i = 0; i < im.params().size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                InstanceMethodParam p = im.params().get(i);
                sb.append(p.typeSource()).append(' ').append(p.name());
            }
            sb.append(')');
            if (!im.thrownTypes().isEmpty()) {
                sb.append(" throws ");
                for (int i = 0; i < im.thrownTypes().size(); i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    sb.append(im.thrownTypes().get(i));
                }
            }
            sb.append(" {\n");
            sb.append(indent).append("    ");
            if (!im.returnsVoid()) {
                sb.append("return ");
            }
            sb.append(im.declaringInterfaceQualifiedName()).append('.');
            if (!im.callTypeArgNames().isEmpty()) {
                sb.append('<');
                for (int i = 0; i < im.callTypeArgNames().size(); i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    sb.append(im.callTypeArgNames().get(i));
                }
                sb.append('>');
            }
            sb.append(im.methodName()).append("(this");
            for (InstanceMethodParam p : im.params()) {
                sb.append(", ").append(p.name());
            }
            sb.append(");\n");
            sb.append(indent).append("}\n\n");
        }
    }

    static String eraseSourceType(String typeSource) {
        StringBuilder sb = new StringBuilder(typeSource.length());
        int depth = 0;
        for (int i = 0; i < typeSource.length(); i++) {
            char c = typeSource.charAt(i);
            if (c == '<') {
                depth++;
            } else if (c == '>') {
                depth--;
            } else if (depth == 0) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private String resolveTypeSource(TypeMirror type, Set<String> typeParamScope, IntraUnitSymbols intraSymbols) {
        if (containsErrorType(type)) {
            return intraSymbols != null ? intraSymbols.resolveErrorTypeSource(type, typeParamScope) : null;
        }
        return formatType(type);
    }

    private String findConflictingInstanceMethodAnnotation(ExecutableElement method) {
        if (findAnnotation(method, POST_BUILD_FQCN) != null) {
            return "@PostBuild";
        }
        if (findAnnotation(method, DERIVED_FQCN) != null) {
            return "@Derived";
        }
        if (findAnnotation(method, DEFAULTS_TO_STRING_FQCN) != null) {
            return "@DefaultsToString";
        }
        if (findAnnotation(method, DEFAULTS_TO_INTEGER_FQCN) != null) {
            return "@DefaultsToInteger";
        }
        if (findAnnotation(method, DEFAULTS_TO_BOOLEAN_FQCN) != null) {
            return "@DefaultsToBoolean";
        }
        if (findAnnotation(method, DEFAULTS_TO_CLASS_FQCN) != null) {
            return "@DefaultsToClass";
        }
        if (findAnnotation(method, TRANSFORM_BY_FQCN) != null) {
            return "@TransformBy";
        }
        return null;
    }

    void error(Element element, String message) {
        messager.printMessage(Diagnostic.Kind.ERROR, message, element);
    }

    void warn(Element element, String message) {
        messager.printMessage(Diagnostic.Kind.WARNING, message, element);
    }
}
