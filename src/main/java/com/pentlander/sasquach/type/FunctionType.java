package com.pentlander.sasquach.type;

import static java.util.Objects.requireNonNull;
import static java.util.stream.Collectors.joining;

import com.pentlander.sasquach.ast.expression.FunctionParameter;
import com.pentlander.sasquach.runtime.bootstrap.Func;
import com.pentlander.sasquach.tast.TFunctionParameter;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Type of a function, including the parameter types, the type parameters, and return type.
 */
public record FunctionType(List<Param> parameters,
                           List<TypeParameter> typeParameters, Type returnType) implements
    ParameterizedType, TypeNester {
  public FunctionType {
    requireNonNull(parameters);
    requireNonNull(typeParameters);
  }

  @Override
  public String typeNameStr() {
    return parameterTypes().stream().map(Type::typeNameStr).collect(joining(", ", "(", "): "))
        + returnType.typeNameStr();
  }

  @Override
  public ClassDesc classDesc() {
    return Func.class.describeConstable().orElseThrow();
  }

  public List<Type> parameterTypes() {
    return parameters().stream().map(Param::type).toList();
  }

  public MethodTypeDesc functionTypeDesc() {
    return MethodTypeDesc.of(
        returnType.classDesc(),
        parameterTypes().stream().map(Type::classDesc).toArray(ClassDesc[]::new));
  }

  @Override
  public String internalName() {
    return Func.class.getName().replace('.', '/');
  }

  @Override
  public String toPrettyString() {
    var typeParams = !typeParameters.isEmpty() ? typeParameters.stream()
        .map(TypeParameter::name)
        .map(Object::toString)
        .collect(joining(", ", "[", "]")) : "";
    return typeParams + parameterTypes().stream()
        .map(Type::toPrettyString)
        .collect(joining(", ", "(", ")")) + " -> " + returnType.toPrettyString();
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof FunctionType that && parameters.equals(that.parameters)
        && returnType.equals(that.returnType);
  }

  @Override
  public int hashCode() {
    return Objects.hash(parameterTypes(), returnType);
  }

  public record Param(Type type) {
    public static Param from(FunctionParameter funcParam) {
      return new Param(funcParam.type().orElseThrow());
    }

    public static Param from(TFunctionParameter funcParam) {
      return new Param(funcParam.type());
    }

    public Param mapType(Function<Type, Type> mapper) {
      return new Param(mapper.apply(type));
    }
  }
}
