package me.mywiki.configurator.processor;

import java.util.ArrayList;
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
import me.mywiki.configurator.PostBuild;
import me.mywiki.configurator.ReflectiveConfigurator;

/**
 * Shared JSR 269 type, annotation, default-value, and transformer validation helpers
 * used by both {@link ModelExtractor} and {@link RecordModelExtractor}.
 */
final class ProcessorSupport {

    static final String DERIVED_FQCN = Derived.class.getCanonicalName();
    static final String POST_BUILD_FQCN = PostBuild.class.getCanonicalName();
    static final String DEFAULTS_TO_STRING_FQCN = ReflectiveConfigurator.DefaultsToString.class.getCanonicalName();
    static final String DEFAULTS_TO_INTEGER_FQCN = ReflectiveConfigurator.DefaultsToInteger.class.getCanonicalName();
    static final String DEFAULTS_TO_CLASS_FQCN = ReflectiveConfigurator.DefaultsToClass.class.getCanonicalName();
    static final String TRANSFORM_BY_FQCN = ReflectiveConfigurator.TransformBy.class.getCanonicalName();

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
    final TypeElement functionType;

    ProcessorSupport(Elements elements, Types types, Messager messager) {
        this.elements = elements;
        this.types = types;
        this.messager = messager;
        this.objectType = elements.getTypeElement("java.lang.Object");
        this.stringType = elements.getTypeElement("java.lang.String");
        this.integerType = elements.getTypeElement("java.lang.Integer");
        this.functionType = elements.getTypeElement("java.util.function.Function");
    }

    DefaultResolution resolvePropertyDefault(
            ExecutableElement method,
            String propName,
            TypeMirror propType,
            boolean isDefault,
            String packageName,
            boolean finalRound) {
        AnnotationMirror defStr = findAnnotation(method, DEFAULTS_TO_STRING_FQCN);
        AnnotationMirror defInt = findAnnotation(method, DEFAULTS_TO_INTEGER_FQCN);
        AnnotationMirror defCls = findAnnotation(method, DEFAULTS_TO_CLASS_FQCN);

        int annDefCount = (defStr != null ? 1 : 0) + (defInt != null ? 1 : 0) + (defCls != null ? 1 : 0);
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
            if (!isDefaultClassCompatible(clsEl, propType)) {
                error(method, "Property '" + propName + "': @DefaultsToClass value " + clsEl.getQualifiedName()
                        + " is not safely assignable to " + formatType(propType));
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
                sb.append(types.erasure(params.get(i)).toString());
            }
        } catch (IllegalArgumentException ex) {
            List<? extends VariableElement> params = method.getParameters();
            for (int i = 0; i < params.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(types.erasure(params.get(i).asType()).toString());
            }
        }
        sb.append(')');
        return sb.toString();
    }

    boolean matchesGeneratedType(
            TypeMirror actualType,
            String packageName,
            String targetSimpleName,
            TypeElement ownerElement,
            ExecutableElement methodScope,
            List<ConfigModel.TypeParam> typeParams) {
        String fqcn = packageName.isEmpty() ? targetSimpleName : packageName + "." + targetSimpleName;
        if (actualType.getKind() == TypeKind.ERROR) {
            String text = actualType.toString().trim();
            int lt = text.indexOf('<');
            String raw = lt >= 0 ? text.substring(0, lt).trim() : text;
            if (!raw.equals(targetSimpleName) && !raw.equals(fqcn)) {
                return false;
            }
            if (typeParams.isEmpty()) {
                return lt < 0;
            }
            if (lt < 0 || !text.endsWith(">")) {
                return false;
            }
            String inner = text.substring(lt + 1, text.length() - 1).trim();
            String[] parts = inner.split(",");
            if (parts.length != typeParams.size()) {
                return false;
            }
            if (methodScope != null && methodScope.getModifiers().contains(Modifier.STATIC)) {
                List<? extends TypeParameterElement> mParams = methodScope.getTypeParameters();
                if (mParams.size() != typeParams.size()) {
                    return false;
                }
                for (int i = 0; i < mParams.size(); i++) {
                    if (!parts[i].trim().equals(mParams.get(i).getSimpleName().toString())) {
                        return false;
                    }
                }
                return true;
            }
            for (int i = 0; i < typeParams.size(); i++) {
                if (!parts[i].trim().equals(typeParams.get(i).name())) {
                    return false;
                }
            }
            return true;
        }
        if (actualType.getKind() == TypeKind.DECLARED) {
            DeclaredType dt = (DeclaredType) actualType;
            if (dt.asElement() instanceof TypeElement te) {
                if (!te.getQualifiedName().contentEquals(fqcn)) {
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

    boolean isDefaultClassCompatible(TypeElement clsEl, TypeMirror propType) {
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
            return false;
        }
        return switch (type.getKind()) {
            case ERROR -> true;
            case ARRAY -> containsErrorType(((ArrayType) type).getComponentType());
            case DECLARED -> {
                DeclaredType dt = (DeclaredType) type;
                if (containsErrorType(dt.getEnclosingType())) {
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
                yield containsErrorType(wt.getExtendsBound()) || containsErrorType(wt.getSuperBound());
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
            return types.isSameType(m.getParameters().get(0).asType(), objectType.asType());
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
            TypeElement annEl = (TypeElement) am.getAnnotationType().asElement();
            if (annEl.getQualifiedName().contentEquals(fqcn)) {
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
            if ("Nullable".equals(am.getAnnotationType().asElement().getSimpleName().toString())) {
                return true;
            }
        }
        for (AnnotationMirror am : propType.getAnnotationMirrors()) {
            if ("Nullable".equals(am.getAnnotationType().asElement().getSimpleName().toString())) {
                return true;
            }
        }
        return false;
    }

    static String isSetMethodName(String propName) {
        return "is" + Character.toUpperCase(propName.charAt(0)) + propName.substring(1) + "Set";
    }

    List<ExecutableElement> collectPostBuildMethods(TypeElement iface) {
        List<ExecutableElement> out = new ArrayList<>();
        collectPostBuildMethodsRecursive(iface, new LinkedHashSet<>(), out);
        return out;
    }

    private void collectPostBuildMethodsRecursive(
            TypeElement currentIface,
            Set<TypeElement> visited,
            List<ExecutableElement> out) {
        if (!visited.add(currentIface)) {
            return;
        }
        for (TypeMirror superIface : currentIface.getInterfaces()) {
            if (superIface.getKind() == TypeKind.DECLARED
                    && ((DeclaredType) superIface).asElement() instanceof TypeElement te) {
                collectPostBuildMethodsRecursive(te, visited, out);
            }
        }
        for (Element enclosed : currentIface.getEnclosedElements()) {
            if (enclosed.getKind() == ElementKind.METHOD) {
                ExecutableElement method = (ExecutableElement) enclosed;
                if (findAnnotation(method, POST_BUILD_FQCN) != null) {
                    out.add(method);
                }
            }
        }
    }

    void error(Element element, String message) {
        messager.printMessage(Diagnostic.Kind.ERROR, message, element);
    }
}
