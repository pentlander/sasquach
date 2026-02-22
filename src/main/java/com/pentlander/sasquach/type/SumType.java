package com.pentlander.sasquach.type;

import static com.pentlander.sasquach.type.TypeUtils.typeWithParamsToString;

import com.pentlander.sasquach.name.QualifiedTypeName;
import java.lang.constant.ClassDesc;
import java.util.List;

public record SumType(QualifiedTypeName qualifiedTypeName,
                      List<TypeParameter> typeParameters, List<VariantType> types) implements ParameterizedType,
    TypeNester {
  @Override
  public String typeNameStr() {
    return qualifiedTypeName.simpleName().toString();
  }

  @Override
  public ClassDesc classDesc() {
    return internalClassDesc();
  }

  @Override
  public String internalName() {
    return qualifiedTypeName.toString().replace(".", "/");
  }

  public ClassDesc internalClassDesc() {
    return ClassDesc.ofInternalName(internalName());
  }

  @Override
  public String toPrettyString() {
    return typeWithParamsToString(qualifiedTypeName().toPrettyString(), typeParameters);
  }
}
