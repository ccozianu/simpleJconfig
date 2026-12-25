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
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;

import me.mywiki.configurator.SimpleRecord;

/**
 * Extracts and validates a {@link RecordModel} from a {@code @SimpleRecord}-annotated {@code I<Name>RO} interface
 * placed inside an {@code Sjc<TopLevel>} shadow namespace.
 */
final class RecordModelExtractor {

    record ExtractionResult(ModelExtractor.Status status, RecordModel model) {
        static ExtractionResult ok(RecordModel model) {
            return new ExtractionResult(ModelExtractor.Status.OK, model);
        }

        static ExtractionResult deferred() {
            return new ExtractionResult(ModelExtractor.Status.DEFERRED, null);
        }

        static ExtractionResult error() {
            return new ExtractionResult(ModelExtractor.Status.ERROR, null);
        }
    }

    static final String SIMPLE_RECORD_FQCN = SimpleRecord.class.getCanonicalName();

    private final ProcessorSupport support;
    private final Types types;

    RecordModelExtractor(ProcessorSupport support) {
        this.support = support;
        this.types = support.types;
    }

    RecordModelExtractor(Elements elements, Types types, Messager messager) {
        this(new ProcessorSupport(elements, types, messager));
    }

    /**
     * Pre-computes the generated record class simple name for intra-unit symbol registration,
     * or {@code null} if the interface or annotation name is invalid.
     */
    String peekGeneratedSimpleName(TypeElement roElement) {
        if (roElement.getKind() != ElementKind.INTERFACE) {
            return null;
        }
        String roSimpleName = roElement.getSimpleName().toString();
        if (!roSimpleName.startsWith("I")
                || !roSimpleName.endsWith("RO")
                || roSimpleName.length() <= 3
                || !Character.isUpperCase(roSimpleName.charAt(1))) {
            return null;
        }
        String derived = roSimpleName.substring(1, roSimpleName.length() - 2);
        if (!SourceVersion.isIdentifier(derived) || SourceVersion.isKeyword(derived)) {
            return null;
        }
        AnnotationMirror mirror = support.findAnnotation(roElement, SIMPLE_RECORD_FQCN);
        String customName = support.getStringAttribute(mirror, "name");
        if (customName != null && !customName.isEmpty()) {
            if (!SourceVersion.isIdentifier(customName) || SourceVersion.isKeyword(customName)) {
                return null;
            }
            return customName;
        }
        return derived;
    }

    ExtractionResult extract(
            TypeElement roElement,
            ProcessorSupport.ShadowPlacement placement,
            ProcessorSupport.IntraUnitSymbols intraSymbols,
            Map<TypeElement, List<ExecutableElement>> roundPostBuildIndex,
            Map<TypeElement, List<ExecutableElement>> roundInstanceMethodIndex,
            boolean isEcj,
            List<ProcessorSupport.PendingEcjHookCheck> pendingEcjChecks,
            boolean finalRound) {
        if (roElement.getKind() != ElementKind.INTERFACE) {
            support.error(roElement, "@SimpleRecord can only be applied to interfaces");
            return ExtractionResult.error();
        }
        if (!support.isAccessibleFromPackage(roElement)) {
            support.error(roElement, "@SimpleRecord interface and its enclosing types must not be private");
            return ExtractionResult.error();
        }

        for (TypeMirror superIface : roElement.getInterfaces()) {
            if (support.containsErrorType(superIface)) {
                if (!finalRound) {
                    return ExtractionResult.deferred();
                }
                support.error(roElement, "Unresolved superinterface: " + superIface);
                return ExtractionResult.error();
            }
        }
        if (support.hasUnresolvedTypeParamBounds(roElement)) {
            if (!finalRound) {
                return ExtractionResult.deferred();
            }
            support.error(roElement, "Unresolved type parameter bound on " + roElement.getSimpleName());
            return ExtractionResult.error();
        }

        String roSimpleName = roElement.getSimpleName().toString();
        if (!roSimpleName.startsWith("I")
                || !roSimpleName.endsWith("RO")
                || roSimpleName.length() <= 3
                || !Character.isUpperCase(roSimpleName.charAt(1))) {
            support.error(roElement, "@SimpleRecord interface name must follow the 'I<Name>RO' convention "
                    + "(e.g. IMyRecordRO), got '" + roSimpleName + "'");
            return ExtractionResult.error();
        }
        String derivedRecordName = roSimpleName.substring(1, roSimpleName.length() - 2);
        if (!SourceVersion.isIdentifier(derivedRecordName) || SourceVersion.isKeyword(derivedRecordName)) {
            support.error(roElement, "@SimpleRecord derived record name '" + derivedRecordName
                    + "' from '" + roSimpleName + "' is not a valid Java identifier");
            return ExtractionResult.error();
        }

        AnnotationMirror recordMirror = support.findAnnotation(roElement, SIMPLE_RECORD_FQCN);
        String customName = support.getStringAttribute(recordMirror, "name");
        String customBuilderName = support.getStringAttribute(recordMirror, "builderName");

        String recordSimpleName;
        if (customName != null && !customName.isEmpty()) {
            if (!SourceVersion.isIdentifier(customName) || SourceVersion.isKeyword(customName)) {
                support.error(roElement, "@SimpleRecord name '" + customName + "' is not a valid Java identifier");
                return ExtractionResult.error();
            }
            if (customName.equals(roSimpleName)) {
                support.error(roElement, "@SimpleRecord generated class name '" + customName
                        + "' collides with the interface name");
                return ExtractionResult.error();
            }
            recordSimpleName = customName;
        } else {
            recordSimpleName = derivedRecordName;
        }

        if (placement.enclosingShadowSimpleNames().contains(recordSimpleName)) {
            support.error(roElement, "@SimpleRecord generated class name '" + recordSimpleName
                    + "' collides with enclosing shadow namespace class");
            return ExtractionResult.error();
        }

        String builderSimpleName;
        if (customBuilderName != null && !customBuilderName.isEmpty()) {
            if (!SourceVersion.isIdentifier(customBuilderName) || SourceVersion.isKeyword(customBuilderName)) {
                support.error(roElement, "@SimpleRecord builderName '" + customBuilderName + "' is not a valid Java identifier");
                return ExtractionResult.error();
            }
            builderSimpleName = customBuilderName;
        } else {
            builderSimpleName = "Builder";
        }

        if (recordSimpleName.equals(builderSimpleName)) {
            support.error(roElement, "@SimpleRecord record name and nested builder name must differ: '" + recordSimpleName + "'");
            return ExtractionResult.error();
        }
        if (placement.enclosingShadowSimpleNames().contains(builderSimpleName)
                || "_Frozen".equals(builderSimpleName)
                || "_DefaultResolver".equals(builderSimpleName)) {
            support.error(roElement, "@SimpleRecord nested builder name '" + builderSimpleName
                    + "' collides with an enclosing shadow or internal helper class");
            return ExtractionResult.error();
        }

        String packageName = placement.packageName();
        String roQualifiedName = roElement.getQualifiedName().toString();
        List<ConfigModel.TypeParam> typeParams = support.extractTypeParams(roElement);
        Set<String> ownerTypeParamNames = ProcessorSupport.typeParamNameSet(typeParams);
        DeclaredType roDeclaredType = (DeclaredType) roElement.asType();
        TypeMirror erasedRoType = types.erasure(roDeclaredType);

        String generatedFqcn = placement.containerQualifiedName() + "." + recordSimpleName;
        String fullBuilderFqcn = generatedFqcn + "." + builderSimpleName;
        String expectedBuilderDisplay = recordSimpleName + "." + builderSimpleName + ProcessorSupport.formatTypeArgs(typeParams);

        List<ExecutableElement> instanceMethods = support.collectInterfaceMethods(roElement);
        List<ExecutableElement> postBuildCandidates = support.collectPostBuildMethods(roElement, roundPostBuildIndex);
        List<ExecutableElement> instanceMethodCandidates =
                support.collectInstanceMethods(roElement, roundInstanceMethodIndex);

        boolean hasErrors = false;
        boolean declaresCloneBuilder = false;
        boolean declaresFreeze = false;
        boolean hasFromCollisionOnRecord = false;
        boolean hasFromCollisionOnBuilder = false;
        boolean hasCopyOfCollision = false;
        boolean hasFreezeOfCollision = false;

        List<RecordModel.PostBuildHook> postBuildHooks = new ArrayList<>();
        Set<ExecutableElement> seenPostBuildElements = new LinkedHashSet<>();
        if (!support.validatePostBuildHooks(
                roElement,
                postBuildCandidates,
                seenPostBuildElements,
                postBuildHooks,
                expectedBuilderDisplay,
                fullBuilderFqcn,
                recordSimpleName,
                builderSimpleName,
                null,
                typeParams,
                isEcj,
                pendingEcjChecks)) {
            hasErrors = true;
        }

        String expectedClassDisplay = recordSimpleName + ProcessorSupport.formatTypeArgs(typeParams);
        List<ProcessorSupport.ValidatedInstanceMethod> validatedInstanceMethods = new ArrayList<>();
        Set<ExecutableElement> seenInstanceMethodElements = new LinkedHashSet<>();
        ModelExtractor.Status instanceMethodStatus = support.validateInstanceMethods(
                roElement,
                instanceMethodCandidates,
                seenInstanceMethodElements,
                validatedInstanceMethods,
                expectedClassDisplay,
                generatedFqcn,
                recordSimpleName,
                typeParams,
                intraSymbols,
                isEcj,
                finalRound);
        if (instanceMethodStatus == ModelExtractor.Status.DEFERRED) {
            return ExtractionResult.deferred();
        }
        if (instanceMethodStatus == ModelExtractor.Status.ERROR) {
            hasErrors = true;
        }

        Set<String> existingSingleArgMethodSigs = new LinkedHashSet<>();
        for (ExecutableElement method : instanceMethods) {
            if (method.getParameters().size() == 1) {
                existingSingleArgMethodSigs.add(support.erasedSignatureKey(roDeclaredType, method));
            }
        }

        Map<String, RecordModel.PropertyModel> properties = new LinkedHashMap<>();
        Set<String> usedSetterNames = new LinkedHashSet<>();

        for (ExecutableElement method : instanceMethods) {
            if (seenPostBuildElements.contains(method)
                    || seenInstanceMethodElements.contains(method)
                    || support.isObjectContractMethod(method)) {
                continue;
            }

            String mName = method.getSimpleName().toString();
            int paramCount = method.getParameters().size();
            boolean isDefault = method.isDefault();

            if (paramCount == 1) {
                ExecutableType resolvedOneArg = (ExecutableType) types.asMemberOf(roDeclaredType, method);
                TypeMirror p0 = resolvedOneArg.getParameterTypes().get(0);
                if (p0 != null && types.isSameType(types.erasure(p0), erasedRoType)) {
                    if (mName.equals("from")) {
                        hasFromCollisionOnRecord = true;
                    } else if (mName.equals("copyOf")) {
                        hasCopyOfCollision = true;
                    } else if (mName.equals("freezeOf")) {
                        hasFreezeOfCollision = true;
                    }
                }
            }

            if ((mName.equals("done") || mName.equals("doneFrozen") || mName.equals("_prepareForBuild") || mName.equals("_prepareDefault"))
                    && paramCount == 0) {
                support.error(method, "Property name '" + mName + "' is reserved for generated builder methods");
                hasErrors = true;
                continue;
            }

            if (mName.equals("cloneBuilder")) {
                if (paramCount != 0) {
                    support.error(method, "cloneBuilder() must take 0 parameters");
                    hasErrors = true;
                    continue;
                }
                ExecutableType resolved = (ExecutableType) types.asMemberOf(roDeclaredType, method);
                TypeMirror retType = resolved.getReturnType();
                if (!support.matchesGeneratedBuilderType(
                        retType, fullBuilderFqcn, recordSimpleName, builderSimpleName, roElement, null, typeParams)) {
                    support.error(method, "cloneBuilder() must return "
                            + expectedBuilderDisplay
                            + ", got " + ProcessorSupport.formatType(retType));
                    hasErrors = true;
                }
                declaresCloneBuilder = true;
                continue;
            }

            if (mName.equals("freeze")) {
                if (paramCount != 0) {
                    support.error(method, "freeze() must take 0 parameters");
                    hasErrors = true;
                    continue;
                }
                ExecutableType resolved = (ExecutableType) types.asMemberOf(roDeclaredType, method);
                TypeMirror retType = resolved.getReturnType();
                if (!support.isSameGenericElementType(retType, roDeclaredType, roElement, typeParams)) {
                    support.error(method, "freeze() must return " + ProcessorSupport.formatType(roDeclaredType)
                            + ", got " + ProcessorSupport.formatType(retType));
                    hasErrors = true;
                }
                declaresFreeze = true;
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
                support.error(method, "Record property getter '" + mName + "' must take 0 parameters");
                hasErrors = true;
                continue;
            }

            ExecutableType resolved = (ExecutableType) types.asMemberOf(roDeclaredType, method);
            TypeMirror propType = resolved.getReturnType();
            if (propType != null && propType.getKind() == TypeKind.VOID) {
                support.error(method, "Record property getter '" + mName + "' must not return void");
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
                    && types.isSameType(types.erasure(propType), erasedRoType)) {
                hasFromCollisionOnBuilder = true;
            }

            String setterName = javaBeanSetterName(mName);
            String isSetName = ProcessorSupport.isSetMethodName(mName);
            if (!usedSetterNames.add(setterName)) {
                support.error(method, "Property '" + mName + "' produces duplicate JavaBean setter name '" + setterName + "'");
                hasErrors = true;
                continue;
            }
            String erasedPropName = support.containsErrorType(propType)
                    ? ProcessorSupport.eraseSourceType(typeSource)
                    : types.erasure(propType).toString();
            String setterSig = setterName + "(" + erasedPropName + ")";
            if (existingSingleArgMethodSigs.contains(setterSig)) {
                support.error(method, "Generated setter '" + setterName + "(" + typeSource
                        + ")' collides with an existing method on " + roSimpleName);
                hasErrors = true;
                continue;
            }

            ProcessorSupport.DefaultResolution defRes =
                    support.resolvePropertyDefault(method, mName, propType, typeSource, isDefault, packageName, finalRound);
            if (defRes.status() == ModelExtractor.Status.DEFERRED) {
                return ExtractionResult.deferred();
            }
            if (defRes.status() == ModelExtractor.Status.ERROR) {
                hasErrors = true;
                continue;
            }

            ProcessorSupport.TransformResolution trRes =
                    support.resolvePropertyTransform(method, mName, propType, packageName, finalRound);
            if (trRes.status() == ModelExtractor.Status.DEFERRED) {
                return ExtractionResult.deferred();
            }
            if (trRes.status() == ModelExtractor.Status.ERROR) {
                hasErrors = true;
                continue;
            }

            RecordModel.FreezeCopyKind freezeCopyKind = determineFreezeCopyKind(propType, typeSource, isPrimitiveArray);
            boolean excludeFromToString = support.findAnnotation(method, ProcessorSupport.EXCLUDE_FROM_TO_STRING_FQCN) != null;
            boolean excludeFromEquals = support.findAnnotation(method, ProcessorSupport.EXCLUDE_FROM_EQUALS_FQCN) != null;

            properties.put(mName, new RecordModel.PropertyModel(
                    mName,
                    setterName,
                    isSetName,
                    propType,
                    typeSource,
                    effectiveKind,
                    isArray,
                    isPrimitiveArray,
                    nullable,
                    excludeFromToString,
                    excludeFromEquals,
                    freezeCopyKind,
                    defRes.defaultKind(),
                    defRes.defaultLiteral(),
                    defRes.defaultClassGeneric(),
                    trRes.transformerQualifiedName(),
                    trRes.transformerNeedsCast()));
        }

        if (!validatedInstanceMethods.isEmpty()) {
            Map<String, String> existingMemberSigs = new LinkedHashMap<>();
            for (RecordModel.PropertyModel p : properties.values()) {
                existingMemberSigs.put(p.name() + "()", "property getter '" + p.name() + "()'");
                String erasedProp = support.containsErrorType(p.type())
                        ? ProcessorSupport.eraseSourceType(p.typeSource())
                        : types.erasure(p.type()).toString();
                String setterSig = p.setterName() + "(" + erasedProp + ")";
                existingMemberSigs.put(setterSig, "generated setter '" + p.setterName() + "(" + p.typeSource() + ")'");
            }
            if (!properties.containsKey("builder")) {
                existingMemberSigs.put("builder()", "static factory 'builder()'");
            }
            if (!properties.containsKey("create")) {
                existingMemberSigs.put("create()", "static factory 'create()'");
            }
            String erasedRoName = erasedRoType.toString();
            if (!hasFromCollisionOnRecord) {
                existingMemberSigs.put("from(" + erasedRoName + ")", "static factory 'from(" + roQualifiedName + ")'");
            }
            if (!hasCopyOfCollision) {
                existingMemberSigs.put("copyOf(" + erasedRoName + ")", "static factory 'copyOf(" + roQualifiedName + ")'");
            }
            if (!hasFreezeOfCollision) {
                existingMemberSigs.put("freezeOf(" + erasedRoName + ")", "static factory 'freezeOf(" + roQualifiedName + ")'");
            }
            existingMemberSigs.put("cloneBuilder()", "generated method 'cloneBuilder()'");
            existingMemberSigs.put("freeze()", "generated method 'freeze()'");
            if (!support.validateInstanceMethodCollisions(validatedInstanceMethods, existingMemberSigs)) {
                hasErrors = true;
            }
        }

        if (hasErrors) {
            return ExtractionResult.error();
        }

        boolean isPublic = support.isEffectivelyPublic(roElement);
        return ExtractionResult.ok(new RecordModel(
                packageName,
                roQualifiedName,
                roSimpleName,
                recordSimpleName,
                builderSimpleName,
                isPublic,
                declaresCloneBuilder,
                declaresFreeze,
                hasFromCollisionOnRecord,
                hasFromCollisionOnBuilder,
                hasCopyOfCollision,
                hasFreezeOfCollision,
                typeParams,
                new ArrayList<>(properties.values()),
                postBuildHooks,
                ProcessorSupport.unwrapInstanceMethods(validatedInstanceMethods),
                roElement));
    }

    private static RecordModel.FreezeCopyKind determineFreezeCopyKind(
            TypeMirror propType,
            String typeSource,
            boolean isPrimitiveArray) {
        if (isPrimitiveArray) {
            return RecordModel.FreezeCopyKind.PRIMITIVE_ARRAY;
        }
        if (propType != null && propType.getKind() == TypeKind.DECLARED) {
            DeclaredType dt = (DeclaredType) propType;
            if (!dt.getTypeArguments().isEmpty() && dt.asElement() instanceof TypeElement te) {
                String fqcn = te.getQualifiedName().toString();
                if ("java.util.List".equals(fqcn)) {
                    return RecordModel.FreezeCopyKind.LIST;
                }
                if ("java.util.Set".equals(fqcn)) {
                    return RecordModel.FreezeCopyKind.SET;
                }
                if ("java.util.Map".equals(fqcn)) {
                    return RecordModel.FreezeCopyKind.MAP;
                }
            }
        }
        if (typeSource != null && !typeSource.endsWith("[]")) {
            if (typeSource.startsWith("java.util.List<")) {
                return RecordModel.FreezeCopyKind.LIST;
            }
            if (typeSource.startsWith("java.util.Set<")) {
                return RecordModel.FreezeCopyKind.SET;
            }
            if (typeSource.startsWith("java.util.Map<")) {
                return RecordModel.FreezeCopyKind.MAP;
            }
        }
        return RecordModel.FreezeCopyKind.NONE;
    }

    private static String javaBeanSetterName(String propName) {
        return "set" + Character.toUpperCase(propName.charAt(0)) + propName.substring(1);
    }
}
