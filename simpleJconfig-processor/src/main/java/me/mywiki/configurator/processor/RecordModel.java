package me.mywiki.configurator.processor;

import java.util.List;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;

/**
 * Validated intermediate representation of a {@code @SimpleRecord}-annotated {@code I<Name>RO} interface.
 */
final class RecordModel {

    enum FreezeCopyKind {
        NONE,
        LIST,
        SET,
        MAP,
        PRIMITIVE_ARRAY
    }

    record PropertyModel(
            String name,
            String setterName,
            String isSetName,
            TypeMirror type,
            String typeSource,
            TypeKind typeKind,
            boolean isArray,
            boolean isPrimitiveArray,
            boolean nullable,
            boolean excludeFromToString,
            boolean excludeFromEquals,
            FreezeCopyKind freezeCopyKind,
            ConfigModel.DefaultKind defaultKind,
            String defaultLiteral,
            boolean defaultClassGeneric,
            String transformerQualifiedName,
            boolean transformerNeedsCast) {
    }

    record PostBuildHook(
            String declaringInterfaceQualifiedName,
            String methodName,
            boolean isBuilderHook) {
    }

    final String packageName;
    final String roQualifiedName;
    final String roSimpleName;
    final String recordSimpleName;
    final String builderSimpleName;
    final boolean isPublic;
    final boolean declaresCloneBuilder;
    final boolean declaresFreeze;
    final boolean hasFromCollisionOnRecord;
    final boolean hasFromCollisionOnBuilder;
    final boolean hasCopyOfCollision;
    final boolean hasFreezeOfCollision;
    final List<ConfigModel.TypeParam> typeParams;
    final List<PropertyModel> properties;
    final List<PostBuildHook> postBuildHooks;
    final List<ProcessorSupport.InstanceMethodModel> instanceMethods;
    final TypeElement roElement;

    RecordModel(
            String packageName,
            String roQualifiedName,
            String roSimpleName,
            String recordSimpleName,
            String builderSimpleName,
            boolean isPublic,
            boolean declaresCloneBuilder,
            boolean declaresFreeze,
            boolean hasFromCollisionOnRecord,
            boolean hasFromCollisionOnBuilder,
            boolean hasCopyOfCollision,
            boolean hasFreezeOfCollision,
            List<ConfigModel.TypeParam> typeParams,
            List<PropertyModel> properties,
            List<PostBuildHook> postBuildHooks,
            List<ProcessorSupport.InstanceMethodModel> instanceMethods,
            TypeElement roElement) {
        this.packageName = packageName;
        this.roQualifiedName = roQualifiedName;
        this.roSimpleName = roSimpleName;
        this.recordSimpleName = recordSimpleName;
        this.builderSimpleName = builderSimpleName;
        this.isPublic = isPublic;
        this.declaresCloneBuilder = declaresCloneBuilder;
        this.declaresFreeze = declaresFreeze;
        this.hasFromCollisionOnRecord = hasFromCollisionOnRecord;
        this.hasFromCollisionOnBuilder = hasFromCollisionOnBuilder;
        this.hasCopyOfCollision = hasCopyOfCollision;
        this.hasFreezeOfCollision = hasFreezeOfCollision;
        this.typeParams = List.copyOf(typeParams);
        this.properties = List.copyOf(properties);
        this.postBuildHooks = List.copyOf(postBuildHooks);
        this.instanceMethods = List.copyOf(instanceMethods);
        this.roElement = roElement;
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
        sb.append('>');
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
        sb.append('>');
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
            sb.append('?');
        }
        sb.append('>');
        return sb.toString();
    }

    String roTypeRef() {
        return roQualifiedName + typeParamArgs();
    }

    String recordTypeRef() {
        return recordSimpleName + typeParamArgs();
    }

    String builderTypeRef() {
        return builderSimpleName + typeParamArgs();
    }
}
