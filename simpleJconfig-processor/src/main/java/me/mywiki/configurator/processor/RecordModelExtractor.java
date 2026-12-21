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
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;

import me.mywiki.configurator.PostBuild;
import me.mywiki.configurator.SimpleRecord;

/**
 * Extracts and validates a {@link RecordModel} from a {@code @SimpleRecord}-annotated {@code I<Name>RO} interface.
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

    private static final String SIMPLE_RECORD_FQCN = SimpleRecord.class.getCanonicalName();
    private static final String POST_BUILD_FQCN = PostBuild.class.getCanonicalName();

    private final ProcessorSupport support;
    private final Types types;

    RecordModelExtractor(Elements elements, Types types, Messager messager) {
        this.support = new ProcessorSupport(elements, types, messager);
        this.types = types;
    }

    ExtractionResult extract(TypeElement roElement, boolean finalRound) {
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

        String roSimpleName = roElement.getSimpleName().toString();
        if (!roSimpleName.startsWith("I") || !roSimpleName.endsWith("RO") || roSimpleName.length() <= 3) {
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
            recordSimpleName = customName;
        } else {
            recordSimpleName = derivedRecordName;
        }

        String builderSimpleName;
        if (customBuilderName != null && !customBuilderName.isEmpty()) {
            if (!SourceVersion.isIdentifier(customBuilderName) || SourceVersion.isKeyword(customBuilderName)) {
                support.error(roElement, "@SimpleRecord builderName '" + customBuilderName + "' is not a valid Java identifier");
                return ExtractionResult.error();
            }
            builderSimpleName = customBuilderName;
        } else {
            builderSimpleName = recordSimpleName + "Builder";
        }

        if (recordSimpleName.equals(builderSimpleName)) {
            support.error(roElement, "@SimpleRecord record name and builder name must differ: '" + recordSimpleName + "'");
            return ExtractionResult.error();
        }

        String packageName = support.packageOf(roElement);
        String roQualifiedName = roElement.getQualifiedName().toString();
        List<ConfigModel.TypeParam> typeParams = support.extractTypeParams(roElement);
        DeclaredType roDeclaredType = (DeclaredType) roElement.asType();
        TypeMirror erasedRoType = types.erasure(roDeclaredType);

        List<ExecutableElement> instanceMethods = support.collectInterfaceMethods(roElement);
        List<ExecutableElement> postBuildCandidates = collectPostBuildMethods(roElement);

        boolean hasErrors = false;
        boolean declaresCloneBuilder = false;
        boolean declaresFreeze = false;
        boolean hasFromCollisionOnRecord = false;
        boolean hasFromCollisionOnBuilder = false;
        boolean hasCopyOfCollision = false;
        boolean hasFreezeOfCollision = false;

        List<RecordModel.PostBuildHook> postBuildHooks = new ArrayList<>();
        Set<ExecutableElement> seenPostBuildElements = new LinkedHashSet<>();
        for (ExecutableElement hookMethod : postBuildCandidates) {
            seenPostBuildElements.add(hookMethod);
            Set<Modifier> mods = hookMethod.getModifiers();
            boolean isStatic = mods.contains(Modifier.STATIC);
            boolean isDefault = hookMethod.isDefault();
            String hName = hookMethod.getSimpleName().toString();

            if (mods.contains(Modifier.PRIVATE)) {
                support.error(hookMethod, "@PostBuild method '" + hName + "' must not be private");
                hasErrors = true;
                continue;
            }
            if (!isStatic && !isDefault) {
                support.error(hookMethod, "@PostBuild method '" + hName + "' must be either static (taking "
                        + builderSimpleName + ProcessorSupport.formatTypeArgs(typeParams) + ") or default (0 parameters)");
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
                            + builderSimpleName + ProcessorSupport.formatTypeArgs(typeParams));
                    hasErrors = true;
                    continue;
                }
                TypeMirror paramType = hookMethod.getParameters().get(0).asType();
                if (!support.matchesGeneratedType(paramType, packageName, builderSimpleName, roElement, hookMethod, typeParams)) {
                    support.error(hookMethod, "Static @PostBuild method '" + hName + "' parameter must be "
                            + builderSimpleName + ProcessorSupport.formatTypeArgs(typeParams)
                            + " (acts on the partially constructed builder, not the record), got "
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
                            + builderSimpleName + ProcessorSupport.formatTypeArgs(typeParams) + ")");
                    hasErrors = true;
                    continue;
                }
                TypeElement declaringIface = (TypeElement) hookMethod.getEnclosingElement();
                postBuildHooks.add(new RecordModel.PostBuildHook(
                        declaringIface.getQualifiedName().toString(), hName, false));
            }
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
            if (seenPostBuildElements.contains(method) || support.isObjectContractMethod(method)) {
                continue;
            }

            String mName = method.getSimpleName().toString();
            int paramCount = method.getParameters().size();
            boolean isDefault = method.isDefault();

            if (paramCount == 1) {
                ExecutableType resolvedOneArg = (ExecutableType) types.asMemberOf(roDeclaredType, method);
                if (types.isSameType(types.erasure(resolvedOneArg.getParameterTypes().get(0)), erasedRoType)) {
                    if (mName.equals("from")) {
                        hasFromCollisionOnRecord = true;
                    } else if (mName.equals("copyOf")) {
                        hasCopyOfCollision = true;
                    } else if (mName.equals("freezeOf")) {
                        hasFreezeOfCollision = true;
                    }
                }
            }

            if ((mName.equals("done") || mName.equals("doneFrozen") || mName.equals("__create") || mName.equals("_prepareDefault"))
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
                if (!support.matchesGeneratedType(retType, packageName, builderSimpleName, roElement, null, typeParams)) {
                    support.error(method, "cloneBuilder() must return "
                            + builderSimpleName + ProcessorSupport.formatTypeArgs(typeParams)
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
                if (!types.isSameType(retType, roDeclaredType)) {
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
            if (propType.getKind() == TypeKind.VOID) {
                support.error(method, "Record property getter '" + mName + "' must not return void");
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

            boolean nullable = isNullableProperty(method, propType);
            if (nullable && propType.getKind().isPrimitive()) {
                support.error(method, "@Nullable cannot be applied to primitive property '" + mName + "'");
                hasErrors = true;
                continue;
            }

            if (mName.equals("from") && types.isSameType(types.erasure(propType), erasedRoType)) {
                hasFromCollisionOnBuilder = true;
            }

            String setterName = javaBeanSetterName(mName);
            String isSetName = isSetMethodName(mName);
            if (!usedSetterNames.add(setterName)) {
                support.error(method, "Property '" + mName + "' produces duplicate JavaBean setter name '" + setterName + "'");
                hasErrors = true;
                continue;
            }
            String setterSig = setterName + "(" + types.erasure(propType).toString() + ")";
            if (existingSingleArgMethodSigs.contains(setterSig)) {
                support.error(method, "Generated setter '" + setterName + "(" + ProcessorSupport.formatType(propType)
                        + ")' collides with an existing method on " + roSimpleName);
                hasErrors = true;
                continue;
            }

            ProcessorSupport.DefaultResolution defRes =
                    support.resolvePropertyDefault(method, mName, propType, isDefault, packageName, finalRound);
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

            boolean isArray = propType.getKind() == TypeKind.ARRAY;
            boolean isPrimitiveArray = isArray && ((ArrayType) propType).getComponentType().getKind().isPrimitive();
            RecordModel.FreezeCopyKind freezeCopyKind = determineFreezeCopyKind(propType, isPrimitiveArray);

            properties.put(mName, new RecordModel.PropertyModel(
                    mName,
                    setterName,
                    isSetName,
                    propType,
                    ProcessorSupport.formatType(propType),
                    propType.getKind(),
                    isArray,
                    isPrimitiveArray,
                    nullable,
                    freezeCopyKind,
                    defRes.defaultKind(),
                    defRes.defaultLiteral(),
                    defRes.defaultClassGeneric(),
                    trRes.transformerQualifiedName(),
                    trRes.transformerNeedsCast()));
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
                roElement));
    }

    private static boolean isNullableProperty(ExecutableElement method, TypeMirror propType) {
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

    private static RecordModel.FreezeCopyKind determineFreezeCopyKind(TypeMirror propType, boolean isPrimitiveArray) {
        if (isPrimitiveArray) {
            return RecordModel.FreezeCopyKind.PRIMITIVE_ARRAY;
        }
        if (propType.getKind() == TypeKind.DECLARED) {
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
        return RecordModel.FreezeCopyKind.NONE;
    }

    private static String javaBeanSetterName(String propName) {
        return "set" + Character.toUpperCase(propName.charAt(0)) + propName.substring(1);
    }

    private static String isSetMethodName(String propName) {
        return "is" + Character.toUpperCase(propName.charAt(0)) + propName.substring(1) + "Set";
    }

    private List<ExecutableElement> collectPostBuildMethods(TypeElement iface) {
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
                if (support.findAnnotation(method, POST_BUILD_FQCN) != null) {
                    out.add(method);
                }
            }
        }
    }
}
