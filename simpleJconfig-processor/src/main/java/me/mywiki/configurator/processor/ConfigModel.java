package me.mywiki.configurator.processor;

import java.util.List;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;

/**
 * Validated intermediate representation of a {@code @SimpleConfig}-annotated interface.
 */
final class ConfigModel {

    enum DefaultKind {
        NONE,
        STRING,
        INTEGER,
        BOOLEAN,
        CLASS,
        DEFAULT_METHOD
    }

    record TypeParam(String name, String declaration) {
    }

    record PropertyModel(
            String name,
            String isSetName,
            TypeMirror type,
            String typeSource,
            TypeKind typeKind,
            boolean isArray,
            boolean isPrimitiveArray,
            boolean nullable,
            boolean excludeFromToString,
            boolean excludeFromEquals,
            DefaultKind defaultKind,
            String defaultLiteral,
            boolean defaultClassGeneric,
            String transformerQualifiedName,
            boolean transformerNeedsCast) {

        boolean isRequired() {
            return defaultKind == DefaultKind.NONE && !nullable;
        }
    }

    final String packageName;
    final String configQualifiedName;
    final String configSimpleDisplayName;
    final String implSimpleName;
    final boolean conventionMode;
    final boolean isPublic;
    final boolean pairedMode;
    final String builderSimpleName;
    final String builderInterfaceQualifiedName;
    final boolean hasCloneBuilder;
    final boolean hasFromCollisionOnImpl;
    final boolean hasFromCollisionOnBuilder;
    final List<TypeParam> typeParams;
    final List<PropertyModel> properties;
    final List<RecordModel.PostBuildHook> postBuildHooks;
    final List<ProcessorSupport.InstanceMethodModel> instanceMethods;
    final TypeElement configElement;
    final TypeElement pairedBuilderElement;

    ConfigModel(
            String packageName,
            String configQualifiedName,
            String configSimpleDisplayName,
            String implSimpleName,
            boolean conventionMode,
            boolean isPublic,
            boolean pairedMode,
            String builderSimpleName,
            String builderInterfaceQualifiedName,
            boolean hasCloneBuilder,
            boolean hasFromCollisionOnImpl,
            boolean hasFromCollisionOnBuilder,
            List<TypeParam> typeParams,
            List<PropertyModel> properties,
            List<RecordModel.PostBuildHook> postBuildHooks,
            List<ProcessorSupport.InstanceMethodModel> instanceMethods,
            TypeElement configElement,
            TypeElement pairedBuilderElement) {
        this.packageName = packageName;
        this.configQualifiedName = configQualifiedName;
        this.configSimpleDisplayName = configSimpleDisplayName;
        this.implSimpleName = implSimpleName;
        this.conventionMode = conventionMode;
        this.isPublic = isPublic;
        this.pairedMode = pairedMode;
        this.builderSimpleName = builderSimpleName;
        this.builderInterfaceQualifiedName = builderInterfaceQualifiedName;
        this.hasCloneBuilder = hasCloneBuilder;
        this.hasFromCollisionOnImpl = hasFromCollisionOnImpl;
        this.hasFromCollisionOnBuilder = hasFromCollisionOnBuilder;
        this.typeParams = List.copyOf(typeParams);
        this.properties = List.copyOf(properties);
        this.postBuildHooks = List.copyOf(postBuildHooks);
        this.instanceMethods = List.copyOf(instanceMethods);
        this.configElement = configElement;
        this.pairedBuilderElement = pairedBuilderElement;
    }

    String typeParamDeclarations() {
        if (typeParams.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("<");
        for (int i = 0; i < typeParams.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(typeParams.get(i).declaration());
        }
        sb.append(">");
        return sb.toString();
    }

    String typeParamArgs() {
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
        sb.append(">");
        return sb.toString();
    }

    String wildcardTypeArgs() {
        if (typeParams.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("<");
        for (int i = 0; i < typeParams.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append("?");
        }
        sb.append(">");
        return sb.toString();
    }

    String configTypeRef() {
        return configQualifiedName + typeParamArgs();
    }

    String implTypeRef() {
        return implSimpleName + typeParamArgs();
    }

    String builderTypeRef() {
        if (pairedMode) {
            return builderInterfaceQualifiedName + typeParamArgs();
        }
        return builderSimpleName + typeParamArgs();
    }
}
