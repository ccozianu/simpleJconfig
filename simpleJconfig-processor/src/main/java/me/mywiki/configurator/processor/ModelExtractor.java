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
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.TypeParameterElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;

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

    private final ProcessorSupport support;
    private final Types types;

    ModelExtractor(Elements elements, Types types, Messager messager) {
        this.support = new ProcessorSupport(elements, types, messager);
        this.types = types;
    }

    ExtractionResult extract(TypeElement configElement, boolean finalRound) {
        if (configElement.getKind() != ElementKind.INTERFACE) {
            support.error(configElement, "@SimpleConfig can only be applied to interfaces");
            return ExtractionResult.error();
        }
        if (!support.isAccessibleFromPackage(configElement)) {
            support.error(configElement, "@SimpleConfig interface and its enclosing types must not be private");
            return ExtractionResult.error();
        }

        for (TypeMirror superIface : configElement.getInterfaces()) {
            if (support.containsErrorType(superIface)) {
                if (!finalRound) {
                    return ExtractionResult.deferred();
                }
                support.error(configElement, "Unresolved superinterface: " + superIface);
                return ExtractionResult.error();
            }
        }

        String packageName = support.packageOf(configElement);
        String configQualifiedName = configElement.getQualifiedName().toString();
        String ifaceSimpleName = configElement.getSimpleName().toString();
        String flatBaseName = computeFlatName(configElement);

        AnnotationMirror simpleConfigMirror = support.findAnnotation(configElement, SIMPLE_CONFIG_FQCN);
        String customName = support.getStringAttribute(simpleConfigMirror, "name");
        TypeMirror builderClassMirror = support.getTypeMirrorAttribute(simpleConfigMirror, "builder");
        String customBuilderName = support.getStringAttribute(simpleConfigMirror, "builderName");

        if (builderClassMirror != null && builderClassMirror.getKind() == TypeKind.ERROR) {
            if (!finalRound) {
                return ExtractionResult.deferred();
            }
            support.error(configElement, "Unresolved @SimpleConfig builder type: " + builderClassMirror);
            return ExtractionResult.error();
        }

        String derivedConventionName = ProcessorSupport.deriveConventionClassName(ifaceSimpleName);
        boolean conventionMode;
        String implSimpleName;
        if (customName != null && !customName.isEmpty()) {
            if (!SourceVersion.isIdentifier(customName) || SourceVersion.isKeyword(customName)) {
                support.error(configElement, "@SimpleConfig name '" + customName + "' is not a valid Java identifier");
                return ExtractionResult.error();
            }
            if (customName.equals(ifaceSimpleName)) {
                support.error(configElement, "@SimpleConfig generated class name '" + customName
                        + "' collides with the interface name; name the interface 'I" + customName
                        + "' or 'I" + customName + "RO'");
                return ExtractionResult.error();
            }
            implSimpleName = customName;
            conventionMode = true;
        } else if (derivedConventionName != null) {
            implSimpleName = derivedConventionName;
            conventionMode = true;
        } else {
            implSimpleName = flatBaseName + "Impl";
            conventionMode = false;
        }

        boolean pairedMode = builderClassMirror != null && !support.isVoidType(builderClassMirror);
        boolean hasErrors = false;

        TypeElement pairedBuilderElement = null;
        DeclaredType pairedBuilderType = null;
        String builderSimpleName;
        String builderInterfaceQualifiedName = null;

        if (pairedMode) {
            if (customBuilderName != null && !customBuilderName.isEmpty()) {
                support.error(configElement, "@SimpleConfig(builderName=...) cannot be combined with paired builder=...");
                hasErrors = true;
            }
            if (builderClassMirror.getKind() != TypeKind.DECLARED) {
                support.error(configElement, "@SimpleConfig builder must be an interface type");
                return ExtractionResult.error();
            }
            Element builderEl = ((DeclaredType) builderClassMirror).asElement();
            if (builderEl.getKind() != ElementKind.INTERFACE) {
                support.error(configElement, "@SimpleConfig builder must be an interface, got " + builderEl.getKind());
                return ExtractionResult.error();
            }
            pairedBuilderElement = (TypeElement) builderEl;
            if (!support.isAccessibleFromPackage(pairedBuilderElement)) {
                support.error(pairedBuilderElement, "@SimpleConfig builder interface and its enclosing types must not be private");
                return ExtractionResult.error();
            }
            if (pairedBuilderElement.getTypeParameters().size() != configElement.getTypeParameters().size()) {
                support.error(pairedBuilderElement, "Builder interface must declare the same number of type parameters as "
                        + configElement.getSimpleName());
                return ExtractionResult.error();
            }
            pairedBuilderType = instantiateWithConfigTypeParams(pairedBuilderElement, configElement);
            if (pairedBuilderType == null) {
                support.error(pairedBuilderElement, "Builder interface type parameter bounds are incompatible with "
                        + configElement.getSimpleName());
                return ExtractionResult.error();
            }
            builderInterfaceQualifiedName = pairedBuilderElement.getQualifiedName().toString();
            builderSimpleName = pairedBuilderElement.getSimpleName().toString();
        } else if (customBuilderName != null && !customBuilderName.isEmpty()) {
            if (!SourceVersion.isIdentifier(customBuilderName) || SourceVersion.isKeyword(customBuilderName)) {
                support.error(configElement, "@SimpleConfig builderName '" + customBuilderName + "' is not a valid Java identifier");
                return ExtractionResult.error();
            }
            builderSimpleName = customBuilderName;
        } else if (conventionMode) {
            builderSimpleName = implSimpleName + "Builder";
        } else {
            builderSimpleName = flatBaseName + "Builder";
        }

        if (!pairedMode && implSimpleName.equals(builderSimpleName)) {
            support.error(configElement, "@SimpleConfig class name and builder name must differ: '" + implSimpleName + "'");
            return ExtractionResult.error();
        }

        List<ConfigModel.TypeParam> typeParams = support.extractTypeParams(configElement);
        DeclaredType configDeclaredType = (DeclaredType) configElement.asType();
        TypeMirror erasedConfigType = types.erasure(configDeclaredType);

        List<ExecutableElement> readerMethods = support.collectInterfaceMethods(configElement);
        List<ExecutableElement> postBuildCandidates = support.collectPostBuildMethods(configElement);

        // Validate @PostBuild hooks (both 1-arg static builder hooks and 0-arg default validation hooks).
        List<RecordModel.PostBuildHook> postBuildHooks = new ArrayList<>();
        Set<ExecutableElement> seenPostBuildElements = new LinkedHashSet<>();
        for (ExecutableElement hookMethod : postBuildCandidates) {
            seenPostBuildElements.add(hookMethod);
            Set<Modifier> mods = hookMethod.getModifiers();
            boolean isStatic = mods.contains(Modifier.STATIC);
            boolean isDefault = hookMethod.isDefault();
            String hName = hookMethod.getSimpleName().toString();
            String expectedBuilderDisplay = pairedMode
                    ? ProcessorSupport.formatType(pairedBuilderType)
                    : builderSimpleName + ProcessorSupport.formatTypeArgs(typeParams);

            if (mods.contains(Modifier.PRIVATE)) {
                support.error(hookMethod, "@PostBuild method '" + hName + "' must not be private");
                hasErrors = true;
                continue;
            }
            if (!isStatic && !isDefault) {
                support.error(hookMethod, "@PostBuild method '" + hName + "' must be either static (taking "
                        + expectedBuilderDisplay + ") or default (0 parameters)");
                hasErrors = true;
                continue;
            }
            if (hookMethod.getReturnType().getKind() != TypeKind.VOID) {
                support.error(hookMethod, "@PostBuild method '" + hName + "' must return void");
                hasErrors = true;
                continue;
            }

            int pCount = hookMethod.getParameters().size();
            if (isStatic) {
                if (pCount != 1) {
                    support.error(hookMethod, "Static @PostBuild method '" + hName + "' must take 1 parameter of type "
                            + expectedBuilderDisplay);
                    hasErrors = true;
                    continue;
                }
                TypeMirror paramType = hookMethod.getParameters().get(0).asType();
                boolean matchesBuilder = pairedMode
                        ? matchesPairedBuilderHookParam(paramType, pairedBuilderElement, hookMethod, typeParams)
                        : support.matchesGeneratedType(paramType, packageName, builderSimpleName, configElement, hookMethod, typeParams);
                if (!matchesBuilder) {
                    support.error(hookMethod, "Static @PostBuild method '" + hName + "' parameter must be "
                            + expectedBuilderDisplay
                            + " (acts on the partially constructed builder, not the constructed object), got "
                            + ProcessorSupport.formatType(paramType));
                    hasErrors = true;
                    continue;
                }
                TypeElement declaringIface = (TypeElement) hookMethod.getEnclosingElement();
                postBuildHooks.add(new RecordModel.PostBuildHook(
                        declaringIface.getQualifiedName().toString(), hName, true));
            } else {
                if (pCount != 0) {
                    support.error(hookMethod, "Default @PostBuild method '" + hName
                            + "' must take 0 parameters (to initialize builder fields, use a static @PostBuild method taking "
                            + expectedBuilderDisplay + ")");
                    hasErrors = true;
                    continue;
                }
                TypeElement declaringIface = (TypeElement) hookMethod.getEnclosingElement();
                postBuildHooks.add(new RecordModel.PostBuildHook(
                        declaringIface.getQualifiedName().toString(), hName, false));
            }
        }

        boolean hasCloneBuilder = false;
        boolean hasFromCollisionOnImpl = false;
        boolean hasFromCollisionOnBuilder = false;
        Map<String, ConfigModel.PropertyModel> properties = new LinkedHashMap<>();

        for (ExecutableElement method : readerMethods) {
            if (seenPostBuildElements.contains(method) || support.isObjectContractMethod(method)) {
                continue;
            }

            String mName = method.getSimpleName().toString();
            int paramCount = method.getParameters().size();
            boolean isDefault = method.isDefault();

            if (mName.equals("from") && paramCount == 1) {
                ExecutableType resolvedFrom = (ExecutableType) types.asMemberOf(configDeclaredType, method);
                if (types.isSameType(types.erasure(resolvedFrom.getParameterTypes().get(0)), erasedConfigType)) {
                    hasFromCollisionOnImpl = true;
                }
            }

            if ((mName.equals("done") || mName.equals("__newBuilder") || mName.equals("__create")) && paramCount == 0) {
                support.error(method, "Property name '" + mName + "' is reserved for generated builder/factory methods");
                hasErrors = true;
                continue;
            }

            if (mName.equals("cloneBuilder")) {
                if (paramCount != 0) {
                    support.error(method, "cloneBuilder() must take 0 parameters");
                    hasErrors = true;
                    continue;
                }
                ExecutableType resolved = (ExecutableType) types.asMemberOf(configDeclaredType, method);
                TypeMirror retType = resolved.getReturnType();
                if (pairedMode) {
                    if (!types.isSameType(retType, pairedBuilderType)) {
                        support.error(method, "cloneBuilder() must return " + ProcessorSupport.formatType(pairedBuilderType)
                                + ", got " + ProcessorSupport.formatType(retType));
                        hasErrors = true;
                    }
                } else if (!support.matchesGeneratedType(retType, packageName, builderSimpleName, configElement, null, typeParams)) {
                    support.error(method, "cloneBuilder() in single-interface mode must return "
                            + builderSimpleName + ProcessorSupport.formatTypeArgs(typeParams)
                            + ", got " + ProcessorSupport.formatType(retType));
                    hasErrors = true;
                }
                hasCloneBuilder = true;
                continue;
            }

            if (support.findAnnotation(method, ProcessorSupport.DERIVED_FQCN) != null) {
                if (!isDefault) {
                    support.error(method, "@Derived can only be applied to default methods");
                    hasErrors = true;
                }
                continue;
            }

            if (isDefault && paramCount > 0) {
                continue;
            }

            if (paramCount != 0) {
                support.error(method, "Config property getter '" + mName + "' must take 0 parameters");
                hasErrors = true;
                continue;
            }

            ExecutableType resolved = (ExecutableType) types.asMemberOf(configDeclaredType, method);
            TypeMirror propType = resolved.getReturnType();
            if (propType.getKind() == TypeKind.VOID) {
                support.error(method, "Config property getter '" + mName + "' must not return void");
                hasErrors = true;
                continue;
            }
            if (support.containsErrorType(propType)) {
                if (!finalRound) {
                    return ExtractionResult.deferred();
                }
                support.error(method, "Unresolved return type for property '" + mName + "': " + propType);
                hasErrors = true;
                continue;
            }

            boolean nullable = ProcessorSupport.isNullableProperty(method, propType);
            if (nullable && propType.getKind().isPrimitive()) {
                support.error(method, "@Nullable cannot be applied to primitive property '" + mName + "'");
                hasErrors = true;
                continue;
            }

            if (mName.equals("from") && types.isSameType(types.erasure(propType), erasedConfigType)) {
                hasFromCollisionOnBuilder = true;
            }

            ProcessorSupport.DefaultResolution defRes =
                    support.resolvePropertyDefault(method, mName, propType, isDefault, packageName, finalRound);
            if (defRes.status() == Status.DEFERRED) {
                return ExtractionResult.deferred();
            }
            if (defRes.status() == Status.ERROR) {
                hasErrors = true;
                continue;
            }

            ProcessorSupport.TransformResolution trRes =
                    support.resolvePropertyTransform(method, mName, propType, packageName, finalRound);
            if (trRes.status() == Status.DEFERRED) {
                return ExtractionResult.deferred();
            }
            if (trRes.status() == Status.ERROR) {
                hasErrors = true;
                continue;
            }

            boolean isArray = propType.getKind() == TypeKind.ARRAY;
            boolean isPrimitiveArray = isArray && ((ArrayType) propType).getComponentType().getKind().isPrimitive();

            properties.put(mName, new ConfigModel.PropertyModel(
                    mName,
                    ProcessorSupport.isSetMethodName(mName),
                    propType,
                    ProcessorSupport.formatType(propType),
                    propType.getKind(),
                    isArray,
                    isPrimitiveArray,
                    nullable,
                    defRes.defaultKind(),
                    defRes.defaultLiteral(),
                    defRes.defaultClassGeneric(),
                    trRes.transformerQualifiedName(),
                    trRes.transformerNeedsCast()));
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

        boolean isPublic = support.isEffectivelyPublic(configElement);
        return ExtractionResult.ok(new ConfigModel(
                packageName,
                configQualifiedName,
                ifaceSimpleName,
                flatBaseName,
                implSimpleName,
                conventionMode,
                isPublic,
                pairedMode,
                builderSimpleName,
                builderInterfaceQualifiedName,
                hasCloneBuilder,
                hasFromCollisionOnImpl,
                hasFromCollisionOnBuilder,
                typeParams,
                new ArrayList<>(properties.values()),
                postBuildHooks,
                configElement,
                pairedBuilderElement));
    }

    private boolean matchesPairedBuilderHookParam(
            TypeMirror paramType,
            TypeElement pairedBuilderElement,
            ExecutableElement hookMethod,
            List<ConfigModel.TypeParam> typeParams) {
        if (paramType.getKind() != TypeKind.DECLARED) {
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

    private Status validatePairedBuilder(
            TypeElement configElement,
            TypeElement builderElement,
            DeclaredType builderType,
            Map<String, ConfigModel.PropertyModel> configProps,
            boolean finalRound) {
        boolean valid = true;
        DeclaredType configType = (DeclaredType) configElement.asType();

        List<ExecutableElement> builderMethods = support.collectInterfaceMethods(builderElement);
        boolean foundDone = false;
        Set<String> seenBuilderProps = new LinkedHashSet<>();

        for (ExecutableElement method : builderMethods) {
            if (support.isObjectContractMethod(method) || method.isDefault()) {
                continue;
            }
            String mName = method.getSimpleName().toString();
            ExecutableType resolved = (ExecutableType) types.asMemberOf(builderType, method);

            if (support.containsErrorType(resolved.getReturnType())) {
                if (!finalRound) {
                    return Status.DEFERRED;
                }
                support.error(method, "Unresolved return type on builder method '" + mName + "'");
                valid = false;
                continue;
            }
            for (TypeMirror pt : resolved.getParameterTypes()) {
                if (support.containsErrorType(pt)) {
                    if (!finalRound) {
                        return Status.DEFERRED;
                    }
                    support.error(method, "Unresolved parameter type on builder method '" + mName + "'");
                    valid = false;
                }
            }

            if (mName.equals("done")) {
                foundDone = true;
                if (method.getParameters().size() != 0) {
                    support.error(method, "Builder done() must take 0 parameters");
                    valid = false;
                }
                if (!types.isSameType(resolved.getReturnType(), configType)) {
                    support.error(method, "Builder done() must return " + ProcessorSupport.formatType(configType)
                            + ", got " + ProcessorSupport.formatType(resolved.getReturnType()));
                    valid = false;
                }
                continue;
            }

            if (method.getParameters().size() != 1) {
                support.error(method, "Builder setter '" + mName + "' must take exactly 1 parameter");
                valid = false;
                continue;
            }
            if (!types.isSameType(resolved.getReturnType(), builderType)) {
                support.error(method, "Builder setter '" + mName + "' must return " + ProcessorSupport.formatType(builderType)
                        + ", got " + ProcessorSupport.formatType(resolved.getReturnType()));
                valid = false;
            }

            if (!seenBuilderProps.add(mName)) {
                support.error(method, "Duplicate/overloaded abstract builder setter '" + mName + "' is not allowed");
                valid = false;
                continue;
            }

            ConfigModel.PropertyModel prop = configProps.get(mName);
            if (prop == null) {
                support.error(method, "Builder setter '" + mName + "' has no matching property on " + configElement.getSimpleName());
                valid = false;
                continue;
            }
            TypeMirror paramType = resolved.getParameterTypes().get(0);
            if (!types.isSameType(paramType, prop.type())) {
                support.error(method, "Property '" + mName + "': builder setter type (" + ProcessorSupport.formatType(paramType)
                        + ") must match config getter type (" + ProcessorSupport.formatType(prop.type()) + ")");
                valid = false;
            }
        }

        if (!foundDone) {
            support.error(builderElement, "Builder interface " + builderElement.getSimpleName()
                    + " must declare " + ProcessorSupport.formatType(configType) + " done()");
            valid = false;
        }

        for (String propName : configProps.keySet()) {
            if (!seenBuilderProps.contains(propName)) {
                support.error(builderElement, "Builder interface " + builderElement.getSimpleName()
                        + " is missing setter for property '" + propName + "'");
                valid = false;
            }
        }

        return valid ? Status.OK : Status.ERROR;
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
            for (TypeMirror bound : btp.getBounds()) {
                if (!types.isSameType(bound, support.objectType.asType())
                        && !types.isAssignable(ctp.asType(), bound)) {
                    return null;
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

    private static String computeFlatName(TypeElement type) {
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
}
