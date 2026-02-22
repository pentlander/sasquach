package com.pentlander.sasquach.type;

import java.lang.constant.ClassDesc;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Type of a class.
 * <p>This type is used to represent foreign class types.</p>
 */
public record ClassType(Class<?> typeClass, List<Type> typeArguments) implements Type, TypeNester {
  public ClassType(Class<?> typeClass) {
    this(typeClass, List.of());
  }

  @Override
  public String typeNameStr() {
    return typeClass.getName();
  }

  @Override
  public ClassDesc classDesc() {
    return typeClass.describeConstable().orElseThrow();
  }

  @Override
  public String internalName() {
    return typeNameStr().replace(".", "/");
  }

  @Override
  public String toPrettyString() {
    var typeArgs = !typeArguments.isEmpty() ? typeArguments.stream()
        .map(Type::toPrettyString)
        .collect(Collectors.joining(", ", "[", "]")) : "";
    return typeNameStr() + typeArgs;
  }
}
