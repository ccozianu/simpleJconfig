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
import javax.lang.model.type.PrimitiveType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.WildcardType;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic;

import me.mywiki.configurator.Derived;
import me.mywiki.configurator.PostBuild;
import me.mywiki.configurator.ReflectiveConfigurator;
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

    RecordModelExtractor(Elements elements, Types types, Messager messager) {
        this.elements = elements;
        this.types = types;
        this.messager = messager;
        this.objectType = elements.getTypeElement("java.lang.Object");
        this.stringType = elements.getTypeElement("java.lang.String");
        this.integerType = elements.getTypeElement("java.lang.Integer");
        this.functionType = elements.getTypeElement("java.util.function.Function");
    }

    ExtractionResult extract(TypeElement roElement, boolean finalRound) {
        if (roElement.getKind() != ElementKind.INTERFACE) {
            error(roElement, "@SimpleRecord can only be applied to interfaces");
            return ExtractionResult.error();
        }
        if (!isAccessibleFromPackage(roElement)) {
            error(roElement, "@SimpleRecord interface and its enclosing types must not be private");
            return ExtractionResult.error();
        }

        for (TypeMirror superIface : roElement.getInterfaces()) {
            if (containsErrorType(superIface)) {
                if (!finalRound) {
                    return ExtractionResult.deferred();
                }
                error(roElement, "Unresolved superinterface: " + superIface);
                return ExtractionResult.error();
            }
        }

        String roSimpleName = roElement.getSimpleName().toString();
        if (!roSimpleName.startsWith("I") || !roSimpleName.endsWith("RO") || roSimpleName.length() <= 3) {
            error(roElement, "@SimpleRecord interface name must follow the 'I<Name>RO' convention "
                    + "(e.g. IMyRecordRO), got '" + roSimpleName + "'");
            return ExtractionResult.error();
        }
        String derivedRecordName = roSimpleName.substring(1, roSimpleName.length() - 2);
        if (!SourceVersion.isIdentifier(derivedRecordName) || SourceVersion.isKeyword(derivedRecordName)) {
            error(roElement, "@SimpleRecord derived record name '" + derivedRecordName
                    + "' from '" + roSimpleName + "' is not a valid Java identifier");
            return ExtractionResult.error();
        }

        AnnotationMirror recordMirror = findAnnotation(roElement, SIMPLE_RECORD_FQCN);
        String customName = getStringAttribute(recordMirror, "name");
        String customBuilderName = getStringAttribute(recordMirror, "builderName");

        String recordSimpleName;
        if (customName != null && !customName.isEmpty()) {
            if (!SourceVersion.isIdentifier(customName) || SourceVersion.isKeyword(customName)) {
                error(roElement, "@SimpleRecord name '" + customName + "' is not a valid Java identifier");
                return ExtractionResult.error();
            }
            recordSimpleName = customName;
        } else {
            recordSimpleName = derivedRecordName;
        }

        String builderSimpleName;
        if (customBuilderName != null && !customBuilderName.isEmpty()) {
            if (!SourceVersion.isIdentifier(customBuilderName) || SourceVersion.isKeyword(customBuilderName)) {
                error(roElement, "@SimpleRecord builderName '" + customBuilderName + "' is not a valid Java identifier");
                return ExtractionResult.error();
            }
            builderSimpleName = customBuilderName;
        } else {
            builderSimpleName = recordSimpleName + "Builder";
        }

        if (recordSimpleName.equals(builderSimpleName)) {
            error(roElement, "@SimpleRecord record name and builder name must differ: '" + recordSimpleName + "'");
            return ExtractionResult.error();
        }

        PackageElement pkgElement = elements.getPackageOf(roElement);
        String packageName = pkgElement.isUnnamed() ? "" : pkgElement.getQualifiedName().toString();
        String roQualifiedName = roElement.getQualifiedName().toString();
        List<ConfigModel.TypeParam> typeParams = extractTypeParams(roElement);
        DeclaredType roDeclaredType = (DeclaredType) roElement.asType();
        TypeMirror erasedRoType = types.erasure(roDeclaredType);

        List<ExecutableElement> instanceMethods = collectInterfaceMethods(roElement);
        List<ExecutableElement> postBuildCandidates = collectPostBuildMethods(roElement);

        boolean hasErrors = false;
        boolean declaresCloneBuilder = false;
        boolean declaresFreeze = false;
        boolean hasFromCollisionOnRecord = false;
        boolean hasFromCollisionOnBuilder = false;
        boolean hasCopyOfCollision = false;
        boolean hasFreezeOfCollision = false;

        // Validate @PostBuild hooks:
        //  - 1-arg static method taking <BuilderName><TypeArgs> (runs on builder before validation & construction)
        //  - 0-arg default method (runs on validated instance before returning)
        List<RecordModel.PostBuildHook> postBuildHooks = new ArrayList<>();
        Set<ExecutableElement> seenPostBuildElements = new LinkedHashSet<>();
        for (ExecutableElement hookMethod : postBuildCandidates) {
            seenPostBuildElements.add(hookMethod);
            Set<Modifier> mods = hookMethod.getModifiers();
            boolean isStatic = mods.contains(Modifier.STATIC);
            boolean isDefault = hookMethod.isDefault();
            String hName = hookMethod.getSimpleName().toString();

            if (mods.contains(Modifier.PRIVATE)) {
                error(hookMethod, "@PostBuild method '" + hName + "' must not be private");
                hasErrors = true;
                continue;
            }
            if (!isStatic && !isDefault) {
                error(hookMethod, "@PostBuild method '" + hName + "' must be either static (taking "
                        + builderSimpleName + formatTypeArgs(typeParams) + ") or default (0 parameters)");
                hasErrors = true;
                continue;
            }
            if (hookMethod.getReturnType().getKind() != TypeKind.VOID) {
                error(hookMethod, "@PostBuild method '" + hName + "' must return void");
                hasErrors = true;
                continue;
            }

            int pCount = hookMethod.getParameters().size();
            if (isStatic) {
                if (pCount != 1) {
                    error(hookMethod, "Static @PostBuild method '" + hName + "' must take 1 parameter of type "
                            + builderSimpleName + formatTypeArgs(typeParams));
                    hasErrors = true;
                    continue;
                }
                TypeMirror paramType = hookMethod.getParameters().get(0).asType();
                if (!matchesGeneratedType(paramType, packageName, builderSimpleName, roElement, hookMethod, typeParams)) {
                    error(hookMethod, "Static @PostBuild method '" + hName + "' parameter must be "
                            + builderSimpleName + formatTypeArgs(typeParams)
                            + " (acts on the partially constructed builder, not the record), got "
                            + ModelExtractor.formatType(paramType));
                    hasErrors = true;
                    continue;
                }
                TypeElement declaringIface = (TypeElement) hookMethod.getEnclosingElement();
                postBuildHooks.add(new RecordModel.PostBuildHook(
                        declaringIface.getQualifiedName().toString(), hName, true));
            } else {
                if (pCount != 0) {
                    error(hookMethod, "Default @PostBuild method '" + hName
                            + "' must take 0 parameters (to initialize builder fields, use a static @PostBuild method taking "
                            + builderSimpleName + formatTypeArgs(typeParams) + ")");
                    hasErrors = true;
                    continue;
                }
                TypeElement declaringIface = (TypeElement) hookMethod.getEnclosingElement();
                postBuildHooks.add(new RecordModel.PostBuildHook(
                        declaringIface.getQualifiedName().toString(), hName, false));
            }
        }

        // Track existing 1-arg methods on the interface to detect JavaBean setter collisions.
        Set<String> existingSingleArgMethodSigs = new LinkedHashSet<>();
        for (ExecutableElement method : instanceMethods) {
            if (method.getParameters().size() == 1) {
                existingSingleArgMethodSigs.add(erasedSignatureKey(roDeclaredType, method));
            }
        }

        Map<String, RecordModel.PropertyModel> properties = new LinkedHashMap<>();
        Set<String> usedSetterNames = new LinkedHashSet<>();

        for (ExecutableElement method : instanceMethods) {
            if (seenPostBuildElements.contains(method)) {
                continue;
            }
            if (isObjectContractMethod(method)) {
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
                error(method, "Property name '" + mName + "' is reserved for generated builder methods");
                hasErrors = true;
                continue;
            }

            if (mName.equals("cloneBuilder")) {
                if (paramCount != 0) {
                    error(method, "cloneBuilder() must take 0 parameters");
                    hasErrors = true;
                    continue;
                }
                ExecutableType resolved = (ExecutableType) types.asMemberOf(roDeclaredType, method);
                TypeMirror retType = resolved.getReturnType();
                if (!matchesGeneratedType(retType, packageName, builderSimpleName, roElement, null, typeParams)) {
                    error(method, "cloneBuilder() must return "
                            + builderSimpleName + formatTypeArgs(typeParams)
                            + ", got " + ModelExtractor.formatType(retType));
                    hasErrors = true;
                }
                declaresCloneBuilder = true;
                continue;
            }

            if (mName.equals("freeze")) {
                if (paramCount != 0) {
                    error(method, "freeze() must take 0 parameters");
                    hasErrors = true;
                    continue;
                }
                ExecutableType resolved = (ExecutableType) types.asMemberOf(roDeclaredType, method);
                TypeMirror retType = resolved.getReturnType();
                if (!types.isSameType(retType, roDeclaredType)) {
                    error(method, "freeze() must return " + ModelExtractor.formatType(roDeclaredType)
                            + ", got " + ModelExtractor.formatType(retType));
                    hasErrors = true;
                }
                declaresFreeze = true;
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
                error(method, "Record property getter '" + mName + "' must take 0 parameters");
                hasErrors = true;
                continue;
            }

            ExecutableType resolved = (ExecutableType) types.asMemberOf(roDeclaredType, method);
            TypeMirror propType = resolved.getReturnType();
            if (propType.getKind() == TypeKind.VOID) {
                error(method, "Record property getter '" + mName + "' must not return void");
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

            boolean nullable = isNullableProperty(method, propType);
            if (nullable && propType.getKind().isPrimitive()) {
                error(method, "@Nullable cannot be applied to primitive property '" + mName + "'");
                hasErrors = true;
                continue;
            }

            if (mName.equals("from") && types.isSameType(types.erasure(propType), erasedRoType)) {
                hasFromCollisionOnBuilder = true;
            }

            String setterName = javaBeanSetterName(mName);
            String isSetName = isSetMethodName(mName);
            if (!usedSetterNames.add(setterName)) {
                error(method, "Property '" + mName + "' produces duplicate JavaBean setter name '" + setterName + "'");
                hasErrors = true;
                continue;
            }
            String setterSig = setterName + "(" + types.erasure(propType).toString() + ")";
            if (existingSingleArgMethodSigs.contains(setterSig)) {
                error(method, "Generated setter '" + setterName + "(" + ModelExtractor.formatType(propType)
                        + ")' collides with an existing method on " + roSimpleName);
                hasErrors = true;
                continue;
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
                    error(method, "Property '" + mName + "': @DefaultsToString requires String getter, got "
                            + ModelExtractor.formatType(propType));
                    hasErrors = true;
                    continue;
                }
                defaultKind = ConfigModel.DefaultKind.STRING;
                defaultLiteral = ModelExtractor.escapeStringLiteral(getStringAttribute(defStr, "val"));
            } else if (defInt != null) {
                if (propType.getKind() != TypeKind.INT && !types.isSameType(propType, integerType.asType())) {
                    error(method, "Property '" + mName + "': @DefaultsToInteger requires int or Integer getter, got "
                            + ModelExtractor.formatType(propType));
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
                    error(method, "Property '" + mName + "': @DefaultsToClass value " + clsEl.getQualifiedName()
                            + " must be a concrete class");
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
                            + " is not safely assignable to " + ModelExtractor.formatType(propType));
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
                        error(method, "Property '" + mName + "': @TransformBy function input " + ModelExtractor.formatType(inType)
                                + " does not accept property type " + ModelExtractor.formatType(propType));
                        hasErrors = true;
                        continue;
                    }
                    boolean exactOut = producesAssignableOutput(outType, boxedProp);
                    boolean objectOut = isUnboundedObjectOutput(outType);
                    if (!exactOut && !objectOut) {
                        error(method, "Property '" + mName + "': @TransformBy function output " + ModelExtractor.formatType(outType)
                                + " is not assignable to property type " + ModelExtractor.formatType(propType));
                        hasErrors = true;
                        continue;
                    }
                    transformerQualifiedName = fnEl.getQualifiedName().toString();
                    transformerNeedsCast = !exactOut;
                }
            }

            boolean isArray = propType.getKind() == TypeKind.ARRAY;
            boolean isPrimitiveArray = isArray && ((ArrayType) propType).getComponentType().getKind().isPrimitive();
            RecordModel.FreezeCopyKind freezeCopyKind = determineFreezeCopyKind(propType, isPrimitiveArray);

            properties.put(mName, new RecordModel.PropertyModel(
                    mName,
                    setterName,
                    isSetName,
                    propType,
                    ModelExtractor.formatType(propType),
                    propType.getKind(),
                    isArray,
                    isPrimitiveArray,
                    nullable,
                    freezeCopyKind,
                    defaultKind,
                    defaultLiteral,
                    defaultClassGeneric,
                    transformerQualifiedName,
                    transformerNeedsCast));
        }

        if (hasErrors) {
            return ExtractionResult.error();
        }

        boolean isPublic = isEffectivelyPublic(roElement);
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

    private boolean isNullableProperty(ExecutableElement method, TypeMirror propType) {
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

    private RecordModel.FreezeCopyKind determineFreezeCopyKind(TypeMirror propType, boolean isPrimitiveArray) {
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
            if (superIface.getKind() == TypeKind.DECLARED) {
                Element el = ((DeclaredType) superIface).asElement();
                if (el instanceof TypeElement te) {
                    collectPostBuildMethodsRecursive(te, visited, out);
                }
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

    private boolean matchesGeneratedType(
            TypeMirror actualType,
            String packageName,
            String targetSimpleName,
            TypeElement roElement,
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
            Element el = dt.asElement();
            if (el instanceof TypeElement te) {
                if (!te.getQualifiedName().contentEquals(fqcn)) {
                    return false;
                }
                List<? extends TypeMirror> args = dt.getTypeArguments();
                List<? extends TypeParameterElement> expected =
                        (methodScope != null && methodScope.getModifiers().contains(Modifier.STATIC))
                                ? methodScope.getTypeParameters()
                                : roElement.getTypeParameters();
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

    private boolean isDefaultClassCompatible(TypeElement clsEl, TypeMirror propType) {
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

    private List<ConfigModel.TypeParam> extractTypeParams(TypeElement roElement) {
        List<ConfigModel.TypeParam> result = new ArrayList<>();
        for (TypeParameterElement tp : roElement.getTypeParameters()) {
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
                    decl.append(ModelExtractor.formatType(nonObjectBounds.get(i)));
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

    private void error(Element element, String message) {
        messager.printMessage(Diagnostic.Kind.ERROR, message, element);
    }
}
