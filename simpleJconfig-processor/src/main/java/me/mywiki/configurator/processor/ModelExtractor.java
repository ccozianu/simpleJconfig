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
 * Extracts and validates a {@link ConfigModel} from a {@code @SimpleConfig}-annotated {@link TypeElement}
 * placed inside an {@code Sjc<TopLevel>} shadow namespace.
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

    static final String SIMPLE_CONFIG_FQCN = SimpleConfig.class.getCanonicalName();

    private final ProcessorSupport support;
    private final Types types;

    ModelExtractor(ProcessorSupport support) {
        this.support = support;
        this.types = support.types;
    }

    ModelExtractor(Elements elements, Types types, Messager messager) {
        this(new ProcessorSupport(elements, types, messager));
    }

    /**
     * Pre-computes the generated implementation class simple name for intra-unit symbol registration,
     * or {@code null} if the annotation configuration is invalid.
     */
    String peekGeneratedSimpleName(TypeElement configElement) {
        if (configElement.getKind() != ElementKind.INTERFACE) {
            return null;
        }
        String ifaceSimpleName = configElement.getSimpleName().toString();
        AnnotationMirror mirror = support.findAnnotation(configElement, SIMPLE_CONFIG_FQCN);
        String customName = support.getStringAttribute(mirror, "name");
        if (customName != null && !customName.isEmpty()) {
            if (!SourceVersion.isIdentifier(customName)
                    || SourceVersion.isKeyword(customName)
                    || customName.equals(ifaceSimpleName)) {
                return null;
            }
            return customName;
        }
        String derived = ProcessorSupport.deriveConventionClassName(ifaceSimpleName);
        return derived != null ? derived : ifaceSimpleName + "Impl";
    }

    ExtractionResult extract(
            TypeElement configElement,
            ProcessorSupport.ShadowPlacement placement,
            ProcessorSupport.IntraUnitSymbols intraSymbols,
            Map<TypeElement, List<ExecutableElement>> roundPostBuildIndex,
            Map<TypeElement, List<ExecutableElement>> roundInstanceMethodIndex,
            boolean isEcj,
            List<ProcessorSupport.PendingEcjHookCheck> pendingEcjChecks,
            boolean finalRound) {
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
        if (support.hasUnresolvedTypeParamBounds(configElement)) {
            if (!finalRound) {
                return ExtractionResult.deferred();
            }
            support.error(configElement, "Unresolved type parameter bound on " + configElement.getSimpleName());
            return ExtractionResult.error();
        }

        String packageName = placement.packageName();
        String configQualifiedName = configElement.getQualifiedName().toString();
        String ifaceSimpleName = configElement.getSimpleName().toString();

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
            implSimpleName = ifaceSimpleName + "Impl";
            conventionMode = false;
            if (ifaceSimpleName.length() > 2
                    && !"IRO".equals(ifaceSimpleName)
                    && ifaceSimpleName.endsWith("RO")) {
                support.warn(configElement, "@SimpleConfig interface '" + ifaceSimpleName
                        + "' ends with 'RO' but does not start with 'I<Upper>'; generating '"
                        + implSimpleName + "' (did you mean 'I" + ifaceSimpleName + "'?)");
            }
        }

        if (placement.enclosingShadowSimpleNames().contains(implSimpleName)) {
            support.error(configElement, "@SimpleConfig generated class name '" + implSimpleName
                    + "' collides with enclosing shadow namespace class");
            return ExtractionResult.error();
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
        } else {
            builderSimpleName = "Builder";
        }

        if (!pairedMode) {
            if (implSimpleName.equals(builderSimpleName)) {
                support.error(configElement, "@SimpleConfig class name and nested builder name must differ: '" + implSimpleName + "'");
                return ExtractionResult.error();
            }
            if (placement.enclosingShadowSimpleNames().contains(builderSimpleName)
                    || "_DefaultResolver".equals(builderSimpleName)) {
                support.error(configElement, "@SimpleConfig nested builder name '" + builderSimpleName
                        + "' collides with an enclosing shadow or internal helper class");
                return ExtractionResult.error();
            }
        }

        List<ConfigModel.TypeParam> typeParams = support.extractTypeParams(configElement);
        Set<String> ownerTypeParamNames = ProcessorSupport.typeParamNameSet(typeParams);
        DeclaredType configDeclaredType = (DeclaredType) configElement.asType();
        TypeMirror erasedConfigType = types.erasure(configDeclaredType);

        String generatedFqcn = placement.containerQualifiedName() + "." + implSimpleName;
        String fullBuilderFqcn = generatedFqcn + "." + builderSimpleName;
        String expectedBuilderDisplay = pairedMode
                ? ProcessorSupport.formatType(pairedBuilderType)
                : implSimpleName + "." + builderSimpleName + ProcessorSupport.formatTypeArgs(typeParams);

        List<ExecutableElement> readerMethods = support.collectInterfaceMethods(configElement);
        List<ExecutableElement> postBuildCandidates = support.collectPostBuildMethods(configElement, roundPostBuildIndex);
        List<ExecutableElement> instanceMethodCandidates =
                support.collectInstanceMethods(configElement, roundInstanceMethodIndex);

        List<RecordModel.PostBuildHook> postBuildHooks = new ArrayList<>();
        Set<ExecutableElement> seenPostBuildElements = new LinkedHashSet<>();
        if (!support.validatePostBuildHooks(
                configElement,
                postBuildCandidates,
                seenPostBuildElements,
                postBuildHooks,
                expectedBuilderDisplay,
                fullBuilderFqcn,
                implSimpleName,
                builderSimpleName,
                pairedBuilderElement,
                typeParams,
                isEcj,
                pendingEcjChecks)) {
            hasErrors = true;
        }

        String expectedClassDisplay = implSimpleName + ProcessorSupport.formatTypeArgs(typeParams);
        List<ProcessorSupport.ValidatedInstanceMethod> validatedInstanceMethods = new ArrayList<>();
        Set<ExecutableElement> seenInstanceMethodElements = new LinkedHashSet<>();
        Status instanceMethodStatus = support.validateInstanceMethods(
                configElement,
                instanceMethodCandidates,
                seenInstanceMethodElements,
                validatedInstanceMethods,
                expectedClassDisplay,
                generatedFqcn,
                implSimpleName,
                typeParams,
                intraSymbols,
                isEcj,
                finalRound);
        if (instanceMethodStatus == Status.DEFERRED) {
            return ExtractionResult.deferred();
        }
        if (instanceMethodStatus == Status.ERROR) {
            hasErrors = true;
        }

        boolean hasCloneBuilder = false;
        boolean hasFromCollisionOnImpl = false;
        boolean hasFromCollisionOnBuilder = false;
        Map<String, ConfigModel.PropertyModel> properties = new LinkedHashMap<>();

        for (ExecutableElement method : readerMethods) {
            if (seenPostBuildElements.contains(method)
                    || seenInstanceMethodElements.contains(method)
                    || support.isObjectContractMethod(method)) {
                continue;
            }

            String mName = method.getSimpleName().toString();
            int paramCount = method.getParameters().size();
            boolean isDefault = method.isDefault();

            if (mName.equals("from") && paramCount == 1) {
                ExecutableType resolvedFrom = (ExecutableType) types.asMemberOf(configDeclaredType, method);
                TypeMirror p0 = resolvedFrom.getParameterTypes().get(0);
                if (p0 != null && types.isSameType(types.erasure(p0), erasedConfigType)) {
                    hasFromCollisionOnImpl = true;
                }
            }

            if ((mName.equals("done") || mName.equals("__newBuilder") || mName.equals("_prepareForBuild"))
                    && paramCount == 0) {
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
                    if (retType == null || !types.isSameType(retType, pairedBuilderType)) {
                        support.error(method, "cloneBuilder() must return " + ProcessorSupport.formatType(pairedBuilderType)
                                + ", got " + ProcessorSupport.formatType(retType));
                        hasErrors = true;
                    }
                } else if (!support.matchesGeneratedBuilderType(
                        retType, fullBuilderFqcn, implSimpleName, builderSimpleName, configElement, null, typeParams)) {
                    support.error(method, "cloneBuilder() in single-interface mode must return "
                            + expectedBuilderDisplay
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
            if (propType != null && propType.getKind() == TypeKind.VOID) {
                support.error(method, "Config property getter '" + mName + "' must not return void");
                hasErrors = true;
                continue;
            }

            String typeSource;
            TypeKind effectiveKind;
            boolean isArray;
            boolean isPrimitiveArray;
            if (support.containsErrorType(propType)) {
                String intraResolved = intraSymbols != null
                        ? intraSymbols.resolveErrorTypeSource(propType, ownerTypeParamNames)
                        : null;
                if (intraResolved == null) {
                    if (!finalRound) {
                        return ExtractionResult.deferred();
                    }
                    support.error(method, "Unresolved return type for property '" + mName + "': "
                            + ProcessorSupport.formatType(propType));
                    hasErrors = true;
                    continue;
                }
                typeSource = intraResolved;
                isArray = intraResolved.endsWith("[]");
                isPrimitiveArray = false;
                effectiveKind = isArray ? TypeKind.ARRAY : TypeKind.DECLARED;
            } else {
                typeSource = ProcessorSupport.formatType(propType);
                effectiveKind = propType.getKind();
                isArray = effectiveKind == TypeKind.ARRAY;
                isPrimitiveArray = isArray && ((ArrayType) propType).getComponentType().getKind().isPrimitive();
            }

            boolean nullable = ProcessorSupport.isNullableProperty(method, propType);
            if (nullable && effectiveKind.isPrimitive()) {
                support.error(method, "@Nullable cannot be applied to primitive property '" + mName + "'");
                hasErrors = true;
                continue;
            }

            if (mName.equals("from") && !support.containsErrorType(propType)
                    && types.isSameType(types.erasure(propType), erasedConfigType)) {
                hasFromCollisionOnBuilder = true;
            }

            ProcessorSupport.DefaultResolution defRes =
                    support.resolvePropertyDefault(method, mName, propType, typeSource, isDefault, packageName, finalRound);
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

            boolean excludeFromToString = support.findAnnotation(method, ProcessorSupport.EXCLUDE_FROM_TO_STRING_FQCN) != null;
            boolean excludeFromEquals = support.findAnnotation(method, ProcessorSupport.EXCLUDE_FROM_EQUALS_FQCN) != null;

            properties.put(mName, new ConfigModel.PropertyModel(
                    mName,
                    ProcessorSupport.isSetMethodName(mName),
                    propType,
                    typeSource,
                    effectiveKind,
                    isArray,
                    isPrimitiveArray,
                    nullable,
                    excludeFromToString,
                    excludeFromEquals,
                    defRes.defaultKind(),
                    defRes.defaultLiteral(),
                    defRes.defaultClassGeneric(),
                    trRes.transformerQualifiedName(),
                    trRes.transformerNeedsCast()));
        }

        if (pairedMode && !hasErrors) {
            Status pairedStatus = validatePairedBuilder(
                    configElement, pairedBuilderElement, pairedBuilderType, properties, intraSymbols, ownerTypeParamNames, finalRound);
            if (pairedStatus == Status.DEFERRED) {
                return ExtractionResult.deferred();
            }
            if (pairedStatus == Status.ERROR) {
                hasErrors = true;
            }
        }

        if (!validatedInstanceMethods.isEmpty()) {
            Map<String, String> existingMemberSigs = new LinkedHashMap<>();
            for (ConfigModel.PropertyModel p : properties.values()) {
                existingMemberSigs.put(p.name() + "()", "property getter '" + p.name() + "()'");
            }
            if (!properties.containsKey("builder")) {
                existingMemberSigs.put("builder()", "static factory 'builder()'");
            }
            if (!properties.containsKey("create")) {
                existingMemberSigs.put("create()", "static factory 'create()'");
            }
            existingMemberSigs.put("__newBuilder()", "static factory '__newBuilder()'");
            if (!hasFromCollisionOnImpl) {
                existingMemberSigs.put("from(" + erasedConfigType.toString() + ")",
                        "static factory 'from(" + configQualifiedName + ")'");
            }
            if (!pairedMode || hasCloneBuilder) {
                existingMemberSigs.put("cloneBuilder()", "generated method 'cloneBuilder()'");
            }
            if (!support.validateInstanceMethodCollisions(validatedInstanceMethods, existingMemberSigs)) {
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
                ProcessorSupport.unwrapInstanceMethods(validatedInstanceMethods),
                configElement,
                pairedBuilderElement));
    }

    private Status validatePairedBuilder(
            TypeElement configElement,
            TypeElement builderElement,
            DeclaredType builderType,
            Map<String, ConfigModel.PropertyModel> configProps,
            ProcessorSupport.IntraUnitSymbols intraSymbols,
            Set<String> ownerTypeParamNames,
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
                    String intraParam = intraSymbols != null
                            ? intraSymbols.resolveErrorTypeSource(pt, ownerTypeParamNames)
                            : null;
                    if (intraParam == null) {
                        if (!finalRound) {
                            return Status.DEFERRED;
                        }
                        support.error(method, "Unresolved parameter type on builder method '" + mName + "'");
                        valid = false;
                    }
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
            boolean paramHasError = support.containsErrorType(paramType);
            boolean propHasError = support.containsErrorType(prop.type());
            if (paramHasError || propHasError) {
                String paramSource = paramHasError && intraSymbols != null
                        ? intraSymbols.resolveErrorTypeSource(paramType, ownerTypeParamNames)
                        : ProcessorSupport.formatType(paramType);
                if (!prop.typeSource().equals(paramSource)) {
                    support.error(method, "Property '" + mName + "': builder setter type (" + paramSource
                            + ") must match config getter type (" + prop.typeSource() + ")");
                    valid = false;
                }
            } else if (!types.isSameType(paramType, prop.type())) {
                support.error(method, "Property '" + mName + "': builder setter type (" + ProcessorSupport.formatType(paramType)
                        + ") must match config getter type (" + prop.typeSource() + ")");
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
}
