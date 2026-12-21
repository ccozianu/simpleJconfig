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
import javax.lang.model.element.PackageElement;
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
import me.mywiki.configurator.ReflectiveConfigurator;
import me.mywiki.configurator.SimpleConfig;

/**
 * Extracts and validates a {@link ConfigModel} from a {@code @SimpleConfig}-annotated {@link TypeElement}.
 * Supports JSR 269 multi-round deferral when referenced types are not yet generated.
 */
final class ModelExtractor {

    enum Status {
        OK,
        DEFERRED,
        ERROR
    }

    record ExtractionResult(Status status, ConfigModel model) {
        static ExtractionResult ok(ConfigModel model) {
            return new ExtractionResult(Status.OK, model);
        }

        static ExtractionResult deferred() {
            return new ExtractionResult(Status.DEFERRED, null);
        }

        static ExtractionResult error() {
            return new ExtractionResult(Status.ERROR, null);
        }
    }

    private static final String SIMPLE_CONFIG_FQCN = SimpleConfig.class.getCanonicalName();
    private static final String DERIVED_FQCN = Derived.class.getCanonicalName();
    private static final String DEFAULTS_TO_STRING_FQCN = ReflectiveConfigurator.DefaultsToString.class.getCanonicalName();
    private static final String DEFAULTS_TO_INTEGER_FQCN = ReflectiveConfigurator.DefaultsToInteger.class.getCanonicalName();
    private static final String DEFAULTS_TO_CLASS_FQCN = ReflectiveConfigurator.DefaultsToClass.class.getCanonicalName();
    private static final String TRANSFORM_BY_FQCN = ReflectiveConfigurator.TransformBy.class.getCanonicalName();

    private final Elements elements;
    private final Types types;
    private final Messager messager;

    private final TypeElement objectType;
    private final TypeElement stringType;
    private final TypeElement integerType;
    private final TypeElement functionType;

    ModelExtractor(Elements elements, Types types, Messager messager) {
        this.elements = elements;
        this.types = types;
        this.messager = messager;
        this.objectType = elements.getTypeElement("java.lang.Object");
        this.stringType = elements.getTypeElement("java.lang.String");
        this.integerType = elements.getTypeElement("java.lang.Integer");
        this.functionType = elements.getTypeElement("java.util.function.Function");
    }

    ExtractionResult extract(TypeElement configElement, boolean finalRound) {
        if (configElement.getKind() != ElementKind.INTERFACE) {
            error(configElement, "@SimpleConfig can only be applied to interfaces");
            return ExtractionResult.error();
        }
        if (!isAccessibleFromPackage(configElement)) {
            error(configElement, "@SimpleConfig interface and its enclosing types must not be private");
            return ExtractionResult.error();
        }

        // Check superinterfaces for unresolved types before reporting errors.
        for (TypeMirror superIface : configElement.getInterfaces()) {
            if (containsErrorType(superIface)) {
                if (!finalRound) {
                    return ExtractionResult.deferred();
                }
                error(configElement, "Unresolved superinterface: " + superIface);
                return ExtractionResult.error();
            }
        }

        PackageElement pkgElement = elements.getPackageOf(configElement);
        String packageName = pkgElement.isUnnamed() ? "" : pkgElement.getQualifiedName().toString();
        String configQualifiedName = configElement.getQualifiedName().toString();
        String flatBaseName = computeFlatName(configElement);
        String implSimpleName = flatBaseName + "Impl";

        AnnotationMirror simpleConfigMirror = findAnnotation(configElement, SIMPLE_CONFIG_FQCN);
        TypeMirror builderClassMirror = getTypeMirrorAttribute(simpleConfigMirror, "builder");
        String customBuilderName = getStringAttribute(simpleConfigMirror, "builderName");

        if (builderClassMirror != null && builderClassMirror.getKind() == TypeKind.ERROR) {
            if (!finalRound) {
                return ExtractionResult.deferred();
            }
            error(configElement, "Unresolved @SimpleConfig builder type: " + builderClassMirror);
            return ExtractionResult.error();
        }

        boolean pairedMode = builderClassMirror != null && !isVoidType(builderClassMirror);
        boolean hasErrors = false;

        TypeElement pairedBuilderElement = null;
        DeclaredType pairedBuilderType = null;
        String builderSimpleName;
        String builderInterfaceQualifiedName = null;

        if (pairedMode) {
            if (customBuilderName != null && !customBuilderName.isEmpty()) {
                error(configElement, "@SimpleConfig(builderName=...) cannot be combined with paired builder=...");
                hasErrors = true;
            }
            if (builderClassMirror.getKind() != TypeKind.DECLARED) {
                error(configElement, "@SimpleConfig builder must be an interface type");
                return ExtractionResult.error();
            }
            Element builderEl = ((DeclaredType) builderClassMirror).asElement();
            if (builderEl.getKind() != ElementKind.INTERFACE) {
                error(configElement, "@SimpleConfig builder must be an interface, got " + builderEl.getKind());
                return ExtractionResult.error();
            }
            pairedBuilderElement = (TypeElement) builderEl;
            if (!isAccessibleFromPackage(pairedBuilderElement)) {
                error(pairedBuilderElement, "@SimpleConfig builder interface and its enclosing types must not be private");
                return ExtractionResult.error();
            }
            if (pairedBuilderElement.getTypeParameters().size() != configElement.getTypeParameters().size()) {
                error(pairedBuilderElement, "Builder interface must declare the same number of type parameters as "
                        + configElement.getSimpleName());
                return ExtractionResult.error();
            }
            pairedBuilderType = instantiateWithConfigTypeParams(pairedBuilderElement, configElement);
            if (pairedBuilderType == null) {
                error(pairedBuilderElement, "Builder interface type parameter bounds are incompatible with "
                        + configElement.getSimpleName());
                return ExtractionResult.error();
            }
            builderInterfaceQualifiedName = pairedBuilderElement.getQualifiedName().toString();
            builderSimpleName = pairedBuilderElement.getSimpleName().toString();
        } else {
            if (customBuilderName != null && !customBuilderName.isEmpty()) {
                if (!SourceVersion.isIdentifier(customBuilderName) || SourceVersion.isKeyword(customBuilderName)) {
                    error(configElement, "@SimpleConfig builderName '" + customBuilderName + "' is not a valid Java identifier");
                    return ExtractionResult.error();
                }
                builderSimpleName = customBuilderName;
            } else {
                builderSimpleName = flatBaseName + "Builder";
            }
        }

        List<ConfigModel.TypeParam> typeParams = extractTypeParams(configElement);
        DeclaredType configDeclaredType = (DeclaredType) configElement.asType();
        TypeMirror erasedConfigType = types.erasure(configDeclaredType);

        List<ExecutableElement> readerMethods = collectInterfaceMethods(configElement);

        boolean hasCloneBuilder = false;
        boolean hasFromCollisionOnImpl = false;
        boolean hasFromCollisionOnBuilder = false;
        Map<String, ConfigModel.PropertyModel> properties = new LinkedHashMap<>();

        for (ExecutableElement method : readerMethods) {
            String mName = method.getSimpleName().toString();
            int paramCount = method.getParameters().size();
            boolean isDefault = method.isDefault();

            if (isObjectContractMethod(method)) {
                continue;
            }

            if (mName.equals("from") && paramCount == 1) {
                ExecutableType resolvedFrom = (ExecutableType) types.asMemberOf(configDeclaredType, method);
                if (types.isSameType(types.erasure(resolvedFrom.getParameterTypes().get(0)), erasedConfigType)) {
                    hasFromCollisionOnImpl = true;
                }
            }

            if (mName.equals("done") && paramCount == 0) {
                error(method, "Property name 'done' is reserved for the builder terminator method");
                hasErrors = true;
                continue;
            }

            if (mName.equals("__newBuilder") && paramCount == 0) {
                error(method, "Property name '__newBuilder' is reserved for internal factory binding");
                hasErrors = true;
                continue;
            }

            if (mName.equals("cloneBuilder")) {
                if (paramCount != 0) {
                    error(method, "cloneBuilder() must take 0 parameters");
                    hasErrors = true;
                    continue;
                }
                ExecutableType resolved = (ExecutableType) types.asMemberOf(configDeclaredType, method);
                TypeMirror retType = resolved.getReturnType();
                if (pairedMode) {
                    if (!types.isSameType(retType, pairedBuilderType)) {
                        error(method, "cloneBuilder() must return " + formatType(pairedBuilderType)
                                + ", got " + formatType(retType));
                        hasErrors = true;
                    }
                } else {
                    if (!matchesGeneratedBuilderReturnType(retType, packageName, builderSimpleName, configElement, typeParams)) {
                        error(method, "cloneBuilder() in single-interface mode must return "
                                + builderSimpleName + formatTypeArgs(typeParams) + ", got " + formatType(retType));
                        hasErrors = true;
                    }
                }
                hasCloneBuilder = true;
                continue;
            }

            boolean isDerived = findAnnotation(method, DERIVED_FQCN) != null;
            if (isDerived) {
                if (!isDefault) {
                    error(method, "@Derived can only be applied to default methods");
                    hasErrors = true;
                }
                continue;
            }

            if (isDefault && paramCount > 0) {
                continue;
            }

            if (paramCount != 0) {
                error(method, "Config property getter '" + mName + "' must take 0 parameters");
                hasErrors = true;
                continue;
            }

            ExecutableType resolved = (ExecutableType) types.asMemberOf(configDeclaredType, method);
            TypeMirror propType = resolved.getReturnType();
            if (propType.getKind() == TypeKind.VOID) {
                error(method, "Config property getter '" + mName + "' must not return void");
                hasErrors = true;
                continue;
            }
            if (containsErrorType(propType)) {
                if (!finalRound) {
                    return ExtractionResult.deferred();
                }
                error(method, "Unresolved return type for property '" + mName + "': " + propType);
                hasErrors = true;
                continue;
            }

            if (mName.equals("from") && types.isSameType(types.erasure(propType), erasedConfigType)) {
                hasFromCollisionOnBuilder = true;
            }

            // Validate defaults
            AnnotationMirror defStr = findAnnotation(method, DEFAULTS_TO_STRING_FQCN);
            AnnotationMirror defInt = findAnnotation(method, DEFAULTS_TO_INTEGER_FQCN);
            AnnotationMirror defCls = findAnnotation(method, DEFAULTS_TO_CLASS_FQCN);

            int annDefCount = (defStr != null ? 1 : 0) + (defInt != null ? 1 : 0) + (defCls != null ? 1 : 0);
            if (annDefCount > 1) {
                error(method, "Property '" + mName + "': at most one @DefaultsTo* annotation is allowed");
                hasErrors = true;
                continue;
            }
            if (isDefault && annDefCount > 0) {
                error(method, "Property '" + mName + "': cannot combine a default method body with @DefaultsTo*");
                hasErrors = true;
                continue;
            }

            ConfigModel.DefaultKind defaultKind = ConfigModel.DefaultKind.NONE;
            String defaultLiteral = null;
            boolean defaultClassGeneric = false;

            if (isDefault) {
                defaultKind = ConfigModel.DefaultKind.DEFAULT_METHOD;
            } else if (defStr != null) {
                if (!types.isSameType(propType, stringType.asType())) {
                    error(method, "Property '" + mName + "': @DefaultsToString requires String getter, got " + formatType(propType));
                    hasErrors = true;
                    continue;
                }
                defaultKind = ConfigModel.DefaultKind.STRING;
                defaultLiteral = escapeStringLiteral(getStringAttribute(defStr, "val"));
            } else if (defInt != null) {
                if (propType.getKind() != TypeKind.INT && !types.isSameType(propType, integerType.asType())) {
                    error(method, "Property '" + mName + "': @DefaultsToInteger requires int or Integer getter, got " + formatType(propType));
                    hasErrors = true;
                    continue;
                }
                defaultKind = ConfigModel.DefaultKind.INTEGER;
                defaultLiteral = String.valueOf(getIntAttribute(defInt, "val"));
            } else if (defCls != null) {
                TypeMirror clsMirror = getTypeMirrorAttribute(defCls, "val");
                if (clsMirror != null && clsMirror.getKind() == TypeKind.ERROR) {
                    if (!finalRound) {
                        return ExtractionResult.deferred();
                    }
                    error(method, "Property '" + mName + "': unresolved @DefaultsToClass type " + clsMirror);
                    hasErrors = true;
                    continue;
                }
                if (clsMirror == null || clsMirror.getKind() != TypeKind.DECLARED) {
                    error(method, "Property '" + mName + "': @DefaultsToClass requires a concrete class");
                    hasErrors = true;
                    continue;
                }
                TypeElement clsEl = (TypeElement) ((DeclaredType) clsMirror).asElement();
                if (clsEl.getKind() != ElementKind.CLASS || clsEl.getModifiers().contains(Modifier.ABSTRACT)) {
                    error(method, "Property '" + mName + "': @DefaultsToClass value " + clsEl.getQualifiedName() + " must be a concrete class");
                    hasErrors = true;
                    continue;
                }
                if (!hasAccessibleNoArgConstructor(clsEl, packageName)) {
                    error(method, "Property '" + mName + "': @DefaultsToClass value " + clsEl.getQualifiedName()
                            + " must have an accessible no-arg constructor");
                    hasErrors = true;
                    continue;
                }
                if (!isDefaultClassCompatible(clsEl, propType)) {
                    error(method, "Property '" + mName + "': @DefaultsToClass value " + clsEl.getQualifiedName()
                            + " is not safely assignable to " + formatType(propType));
                    hasErrors = true;
                    continue;
                }
                defaultKind = ConfigModel.DefaultKind.CLASS;
                defaultLiteral = clsEl.getQualifiedName().toString();
                defaultClassGeneric = !clsEl.getTypeParameters().isEmpty();
            }

            // Validate @TransformBy
            String transformerQualifiedName = null;
            boolean transformerNeedsCast = false;
            AnnotationMirror transformMirror = findAnnotation(method, TRANSFORM_BY_FQCN);
            if (transformMirror != null) {
                TypeMirror fnMirror = getTypeMirrorAttribute(transformMirror, "_fun");
                if (fnMirror != null && fnMirror.getKind() == TypeKind.ERROR) {
                    if (!finalRound) {
                        return ExtractionResult.deferred();
                    }
                    error(method, "Property '" + mName + "': unresolved @TransformBy function " + fnMirror);
                    hasErrors = true;
                    continue;
                }
                if (fnMirror != null && fnMirror.getKind() == TypeKind.DECLARED) {
                    TypeElement fnEl = (TypeElement) ((DeclaredType) fnMirror).asElement();
                    if (fnEl.getKind() != ElementKind.CLASS || fnEl.getModifiers().contains(Modifier.ABSTRACT)) {
                        error(method, "Property '" + mName + "': @TransformBy function " + fnEl.getQualifiedName()
                                + " must be a concrete class");
                        hasErrors = true;
                        continue;
                    }
                    if (!fnEl.getTypeParameters().isEmpty()) {
                        error(method, "Property '" + mName + "': @TransformBy function " + fnEl.getQualifiedName()
                                + " must not declare class-level type parameters");
                        hasErrors = true;
                        continue;
                    }
                    if (!hasAccessibleNoArgConstructor(fnEl, packageName)) {
                        error(method, "Property '" + mName + "': @TransformBy function " + fnEl.getQualifiedName()
                                + " must have an accessible no-arg constructor");
                        hasErrors = true;
                        continue;
                    }
                    TypeMirror[] fnArgs = resolveFunctionTypeArgs(fnEl.asType());
                    if (fnArgs == null) {
                        error(method, "Property '" + mName + "': @TransformBy class " + fnEl.getQualifiedName()
                                + " must implement java.util.function.Function");
                        hasErrors = true;
                        continue;
                    }
                    TypeMirror boxedProp = boxIfPrimitive(propType);
                    TypeMirror inType = fnArgs[0];
                    TypeMirror outType = fnArgs[1];
                    if (!acceptsAsFunctionInput(boxedProp, inType)) {
                        error(method, "Property '" + mName + "': @TransformBy function input " + formatType(inType)
                                + " does not accept property type " + formatType(propType));
                        hasErrors = true;
                        continue;
                    }
                    boolean exactOut = producesAssignableOutput(outType, boxedProp);
                    boolean objectOut = isUnboundedObjectOutput(outType);
                    if (!exactOut && !objectOut) {
                        error(method, "Property '" + mName + "': @TransformBy function output " + formatType(outType)
                                + " is not assignable to property type " + formatType(propType));
                        hasErrors = true;
                        continue;
                    }
                    transformerQualifiedName = fnEl.getQualifiedName().toString();
                    transformerNeedsCast = !exactOut;
                }
            }

            boolean isArray = propType.getKind() == TypeKind.ARRAY;
            boolean isPrimitiveArray = isArray && ((ArrayType) propType).getComponentType().getKind().isPrimitive();

            properties.put(mName, new ConfigModel.PropertyModel(
                    mName,
                    propType,
                    formatType(propType),
                    propType.getKind(),
                    isArray,
                    isPrimitiveArray,
                    defaultKind,
                    defaultLiteral,
                    defaultClassGeneric,
                    transformerQualifiedName,
                    transformerNeedsCast));
        }

        if (pairedMode && !hasErrors) {
            Status pairedStatus = validatePairedBuilder(
                    configElement, pairedBuilderElement, pairedBuilderType, properties, finalRound);
            if (pairedStatus == Status.DEFERRED) {
                return ExtractionResult.deferred();
            }
            if (pairedStatus == Status.ERROR) {
                hasErrors = true;
            }
        }

        if (hasErrors) {
            return ExtractionResult.error();
        }

        boolean isPublic = isEffectivelyPublic(configElement);
        return ExtractionResult.ok(new ConfigModel(
                packageName,
                configQualifiedName,
                configElement.getSimpleName().toString(),
                flatBaseName,
                implSimpleName,
                isPublic,
                pairedMode,
                builderSimpleName,
                builderInterfaceQualifiedName,
                hasCloneBuilder,
                hasFromCollisionOnImpl,
                hasFromCollisionOnBuilder,
                typeParams,
                new ArrayList<>(properties.values()),
                configElement,
                pairedBuilderElement));
    }

    private Status validatePairedBuilder(
            TypeElement configElement,
            TypeElement builderElement,
            DeclaredType builderType,
            Map<String, ConfigModel.PropertyModel> configProps,
            boolean finalRound) {
        boolean valid = true;
        DeclaredType configType = (DeclaredType) configElement.asType();

        List<ExecutableElement> builderMethods = collectInterfaceMethods(builderElement);
        boolean foundDone = false;
        Set<String> seenBuilderProps = new LinkedHashSet<>();

        for (ExecutableElement method : builderMethods) {
            if (isObjectContractMethod(method)) {
                continue;
            }
            if (method.isDefault()) {
                continue;
            }
            String mName = method.getSimpleName().toString();
            ExecutableType resolved = (ExecutableType) types.asMemberOf(builderType, method);

            if (containsErrorType(resolved.getReturnType())) {
                if (!finalRound) {
                    return Status.DEFERRED;
                }
                error(method, "Unresolved return type on builder method '" + mName + "'");
                valid = false;
                continue;
            }
            for (TypeMirror pt : resolved.getParameterTypes()) {
                if (containsErrorType(pt)) {
                    if (!finalRound) {
                        return Status.DEFERRED;
                    }
                    error(method, "Unresolved parameter type on builder method '" + mName + "'");
                    valid = false;
                }
            }

            if (mName.equals("done")) {
                foundDone = true;
                if (method.getParameters().size() != 0) {
                    error(method, "Builder done() must take 0 parameters");
                    valid = false;
                }
                if (!types.isSameType(resolved.getReturnType(), configType)) {
                    error(method, "Builder done() must return " + formatType(configType)
                            + ", got " + formatType(resolved.getReturnType()));
                    valid = false;
                }
                continue;
            }

            if (method.getParameters().size() != 1) {
                error(method, "Builder setter '" + mName + "' must take exactly 1 parameter");
                valid = false;
                continue;
            }
            if (!types.isSameType(resolved.getReturnType(), builderType)) {
                error(method, "Builder setter '" + mName + "' must return " + formatType(builderType)
                        + ", got " + formatType(resolved.getReturnType()));
                valid = false;
            }

            if (!seenBuilderProps.add(mName)) {
                error(method, "Duplicate/overloaded abstract builder setter '" + mName + "' is not allowed");
                valid = false;
                continue;
            }

            ConfigModel.PropertyModel prop = configProps.get(mName);
            if (prop == null) {
                error(method, "Builder setter '" + mName + "' has no matching property on " + configElement.getSimpleName());
                valid = false;
                continue;
            }
            TypeMirror paramType = resolved.getParameterTypes().get(0);
            if (!types.isSameType(paramType, prop.type())) {
                error(method, "Property '" + mName + "': builder setter type (" + formatType(paramType)
                        + ") must match config getter type (" + formatType(prop.type()) + ")");
                valid = false;
            }
        }

        if (!foundDone) {
            error(builderElement, "Builder interface " + builderElement.getSimpleName()
                    + " must declare " + formatType(configType) + " done()");
            valid = false;
        }

        for (String propName : configProps.keySet()) {
            if (!seenBuilderProps.contains(propName)) {
                error(builderElement, "Builder interface " + builderElement.getSimpleName()
                        + " is missing setter for property '" + propName + "'");
                valid = false;
            }
        }

        return valid ? Status.OK : Status.ERROR;
    }

    /**
     * Collects all non-static, non-private methods on {@code iface} and its superinterfaces,
     * keying by full erased parameter signature so same-arity overloads never clobber each other
     * while subinterface overrides properly replace superinterface declarations.
     */
    private List<ExecutableElement> collectInterfaceMethods(TypeElement iface) {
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
            String sigKey = erasedSignatureKey(rootType, method);
            out.put(sigKey, method);
        }
    }

    private String erasedSignatureKey(DeclaredType rootType, ExecutableElement method) {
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

    private boolean isDefaultClassCompatible(TypeElement clsEl, TypeMirror propType) {
        if (clsEl.getTypeParameters().isEmpty()) {
            return types.isAssignable(clsEl.asType(), propType);
        }
        // Generic class in @DefaultsToClass: only allow when propType is a DeclaredType
        // whose type arguments match the class's type parameters cleanly (e.g. ArrayList<> for List<String>).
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

    private boolean acceptsAsFunctionInput(TypeMirror boxedProp, TypeMirror inType) {
        if (inType.getKind() == TypeKind.WILDCARD) {
            WildcardType wt = (WildcardType) inType;
            if (wt.getSuperBound() != null) {
                return types.isAssignable(boxedProp, wt.getSuperBound());
            }
            return false;
        }
        return types.isAssignable(boxedProp, inType);
    }

    private boolean producesAssignableOutput(TypeMirror outType, TypeMirror boxedProp) {
        if (outType.getKind() == TypeKind.WILDCARD) {
            WildcardType wt = (WildcardType) outType;
            TypeMirror bound = wt.getExtendsBound() != null ? wt.getExtendsBound() : objectType.asType();
            return types.isAssignable(bound, boxedProp);
        }
        return types.isAssignable(outType, boxedProp);
    }

    private boolean isUnboundedObjectOutput(TypeMirror outType) {
        if (outType.getKind() == TypeKind.WILDCARD) {
            WildcardType wt = (WildcardType) outType;
            TypeMirror bound = wt.getExtendsBound();
            return bound == null || types.isSameType(bound, objectType.asType());
        }
        return types.isSameType(outType, objectType.asType());
    }

    private boolean containsErrorType(TypeMirror type) {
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

    private boolean isObjectContractMethod(ExecutableElement m) {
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

    private boolean matchesGeneratedBuilderReturnType(
            TypeMirror retType,
            String packageName,
            String builderSimpleName,
            TypeElement configElement,
            List<ConfigModel.TypeParam> typeParams) {
        String fqcn = packageName.isEmpty() ? builderSimpleName : packageName + "." + builderSimpleName;
        if (retType.getKind() == TypeKind.ERROR) {
            String text = retType.toString().trim();
            int lt = text.indexOf('<');
            String raw = lt >= 0 ? text.substring(0, lt).trim() : text;
            if (!raw.equals(builderSimpleName) && !raw.equals(fqcn)) {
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
            for (int i = 0; i < typeParams.size(); i++) {
                if (!parts[i].trim().equals(typeParams.get(i).name())) {
                    return false;
                }
            }
            return true;
        }
        if (retType.getKind() == TypeKind.DECLARED) {
            DeclaredType dt = (DeclaredType) retType;
            Element el = dt.asElement();
            if (el instanceof TypeElement te) {
                if (!te.getQualifiedName().contentEquals(fqcn)) {
                    return false;
                }
                List<? extends TypeMirror> args = dt.getTypeArguments();
                List<? extends TypeParameterElement> expected = configElement.getTypeParameters();
                if (args.size() != expected.size()) {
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

    private DeclaredType instantiateWithConfigTypeParams(TypeElement target, TypeElement config) {
        List<? extends TypeParameterElement> configParams = config.getTypeParameters();
        List<? extends TypeParameterElement> targetParams = target.getTypeParameters();
        if (configParams.size() != targetParams.size()) {
            return null;
        }
        if (configParams.isEmpty()) {
            return types.getDeclaredType(target);
        }
        TypeMirror[] args = new TypeMirror[configParams.size()];
        for (int i = 0; i < configParams.size(); i++) {
            TypeParameterElement ctp = configParams.get(i);
            TypeParameterElement btp = targetParams.get(i);
            // Verify each config type param satisfies every upper bound on the builder's type param.
            for (TypeMirror bound : btp.getBounds()) {
                if (!types.isSameType(bound, objectType.asType())) {
                    if (!types.isAssignable(ctp.asType(), bound)) {
                        return null;
                    }
                }
            }
            args[i] = ctp.asType();
        }
        try {
            return types.getDeclaredType(target, args);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private List<ConfigModel.TypeParam> extractTypeParams(TypeElement configElement) {
        List<ConfigModel.TypeParam> result = new ArrayList<>();
        for (TypeParameterElement tp : configElement.getTypeParameters()) {
            String name = tp.getSimpleName().toString();
            List<? extends TypeMirror> bounds = tp.getBounds();
            StringBuilder decl = new StringBuilder(name);
            List<TypeMirror> nonObjectBounds = new ArrayList<>();
            for (TypeMirror b : bounds) {
                if (!types.isSameType(b, objectType.asType())) {
                    nonObjectBounds.add(b);
                }
            }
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

    private TypeMirror[] resolveFunctionTypeArgs(TypeMirror type) {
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

    private TypeMirror boxIfPrimitive(TypeMirror type) {
        if (type.getKind().isPrimitive()) {
            return types.boxedClass((PrimitiveType) type).asType();
        }
        return type;
    }

    private boolean hasAccessibleNoArgConstructor(TypeElement cls, String callerPackage) {
        if (cls.getEnclosingElement().getKind() != ElementKind.PACKAGE
                && !cls.getModifiers().contains(Modifier.STATIC)) {
            return false;
        }
        if (!isAccessibleFromPackage(cls, callerPackage)) {
            return false;
        }
        String clsPkg = elements.getPackageOf(cls).isUnnamed()
                ? ""
                : elements.getPackageOf(cls).getQualifiedName().toString();
        boolean samePkg = clsPkg.equals(callerPackage);
        for (Element enclosed : cls.getEnclosedElements()) {
            if (enclosed.getKind() == ElementKind.CONSTRUCTOR) {
                ExecutableElement ctor = (ExecutableElement) enclosed;
                if (ctor.getParameters().isEmpty()) {
                    Set<Modifier> mods = ctor.getModifiers();
                    if (mods.contains(Modifier.PUBLIC)) {
                        return true;
                    }
                    if (!mods.contains(Modifier.PRIVATE) && samePkg) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean isAccessibleFromPackage(TypeElement type) {
        String pkg = elements.getPackageOf(type).isUnnamed()
                ? ""
                : elements.getPackageOf(type).getQualifiedName().toString();
        return isAccessibleFromPackage(type, pkg);
    }

    private boolean isAccessibleFromPackage(TypeElement type, String callerPackage) {
        String targetPkg = elements.getPackageOf(type).isUnnamed()
                ? ""
                : elements.getPackageOf(type).getQualifiedName().toString();
        boolean samePkg = targetPkg.equals(callerPackage);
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

    private boolean isEffectivelyPublic(TypeElement type) {
        Element current = type;
        while (current instanceof TypeElement te) {
            if (!te.getModifiers().contains(Modifier.PUBLIC)) {
                return false;
            }
            current = te.getEnclosingElement();
        }
        return true;
    }

    private String computeFlatName(TypeElement type) {
        List<String> parts = new ArrayList<>();
        Element current = type;
        while (current instanceof TypeElement te) {
            parts.add(te.getSimpleName().toString());
            current = te.getEnclosingElement();
        }
        StringBuilder sb = new StringBuilder();
        for (int i = parts.size() - 1; i >= 0; i--) {
            if (sb.length() > 0) {
                sb.append('_');
            }
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    private AnnotationMirror findAnnotation(Element element, String fqcn) {
        for (AnnotationMirror am : element.getAnnotationMirrors()) {
            TypeElement annEl = (TypeElement) am.getAnnotationType().asElement();
            if (annEl.getQualifiedName().contentEquals(fqcn)) {
                return am;
            }
        }
        return null;
    }

    private AnnotationValue findAttributeValue(AnnotationMirror mirror, String name) {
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

    private TypeMirror getTypeMirrorAttribute(AnnotationMirror mirror, String name) {
        AnnotationValue av = findAttributeValue(mirror, name);
        if (av != null && av.getValue() instanceof TypeMirror tm) {
            return tm;
        }
        return null;
    }

    private String getStringAttribute(AnnotationMirror mirror, String name) {
        AnnotationValue av = findAttributeValue(mirror, name);
        if (av != null && av.getValue() instanceof String s) {
            return s;
        }
        return null;
    }

    private int getIntAttribute(AnnotationMirror mirror, String name) {
        AnnotationValue av = findAttributeValue(mirror, name);
        if (av != null && av.getValue() instanceof Integer i) {
            return i;
        }
        return 0;
    }

    private boolean isVoidType(TypeMirror mirror) {
        if (mirror.getKind() == TypeKind.VOID) {
            return true;
        }
        if (mirror.getKind() == TypeKind.DECLARED) {
            Element el = ((DeclaredType) mirror).asElement();
            if (el instanceof TypeElement te) {
                return te.getQualifiedName().contentEquals("java.lang.Void");
            }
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

    private static String formatTypeArgs(List<ConfigModel.TypeParam> typeParams) {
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

    private void error(Element element, String message) {
        messager.printMessage(Diagnostic.Kind.ERROR, message, element);
    }
}
