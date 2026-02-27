package com.pentlander.sasquach.type;

import static java.util.stream.Collectors.toMap;

import com.pentlander.sasquach.name.UnqualifiedTypeName;
import java.lang.constant.ClassDesc;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * Type utility methods: compatibility checks, unwrapping, and formatting.
 */
public final class Types {
  private Types() {}

  private static final Set<String> OBJECT_METHOD_NAMES = Set.of("equals", "hashCode", "toString");

  /**
   * If {@code clazz} is a functional interface (SAM type), return its single abstract method.
   * Excludes methods that override {@link Object} methods.
   */
  public static Optional<Method> findSamMethod(Class<?> clazz) {
    if (!clazz.isInterface()) return Optional.empty();

    Method sam = null;
    for (var method : clazz.getMethods()) {
      if (Modifier.isAbstract(method.getModifiers()) && !OBJECT_METHOD_NAMES.contains(method.getName())) {
        if (sam != null) return Optional.empty(); // more than one abstract method
        sam = method;
      }
    }
    return Optional.ofNullable(sam);
  }

  /**
   * Determines if {@code dest} is assignable from {@code source}.
   */
  public static boolean isAssignable(Type dest, Type source) {
    // Unwrap resolved named types
    var d = dest instanceof ResolvedNamedType r ? r.type() : dest;
    var s = source instanceof ResolvedNamedType r ? r.type() : source;

    // Same type
    if (d.equals(s)) return true;

    // TypeVariable: unresolved is always compatible (actual resolution is unify's job)
    if (d instanceof TypeVariable tv) {
      return tv.resolvedType().map(t -> isAssignable(t, s)).orElse(true);
    }
    if (s instanceof TypeVariable tv) {
      return tv.resolvedType().map(t -> isAssignable(d, t)).orElse(true);
    }

    return switch (d) {
      case BuiltinType b -> builtinIsAssignable(b, s);
      case ClassType ct -> classIsAssignable(ct, s);
      case FunctionType ft -> funcIsAssignable(ft, s);
      case StructType st -> structIsAssignable(st, s);
      case SumType st -> sumIsAssignable(st, s);
      case ArrayType at -> s instanceof ArrayType(Type elementType)
          && isAssignable(at.elementType(), elementType);
      default -> false;
    };
  }

  private static boolean builtinIsAssignable(BuiltinType dest, Type source) {
    return switch (source) {
      case ClassType ct -> dest.typeClass().equals(ct.typeClass());
      default -> false;
    };
  }

  private static boolean classIsAssignable(ClassType dest, Type source) {
    if (source instanceof ClassType(Class<?> typeClass, List<Type> typeArguments) && dest.typeClass().isAssignableFrom(
        typeClass)) {
      var typeParams = dest.typeClass().getTypeParameters();
      var otherTypeParams = typeClass.getTypeParameters();
      if (typeParams.length == 0 && otherTypeParams.length == 0) {
        return true;
      } else if (typeParams.length != otherTypeParams.length) {
        return false;
      } else if (dest.typeArguments().size() != typeArguments.size()) {
        return false;
      }

      for (int i = 0; i < typeParams.length; i++) {
        if (!isAssignable(dest.typeArguments().get(i), typeArguments.get(i))) {
          return false;
        }
      }
      return true;
    } else if (source instanceof BuiltinType bt) {
      return dest.typeClass().isAssignableFrom(bt.typeClass());
    } else if (source instanceof FunctionType ft) {
      return findSamMethod(dest.typeClass())
          .map(sam -> sam.getParameterCount() == ft.parameterTypes().size())
          .orElse(false);
    }
    return dest.typeClass().equals(Object.class);
  }

  private static boolean funcIsAssignable(FunctionType dest, Type source) {
    if (!(source instanceof FunctionType other)) return false;

    var paramCount = dest.parameterTypes().size();
    if (paramCount != other.parameterTypes().size()) return false;

    var paramTypes = new HashMap<NamedType, Type>();
    for (int i = 0; i < paramCount; i++) {
      var paramType = dest.parameterTypes().get(i);
      var otherParamType = other.parameterTypes().get(i);
      if (paramType instanceof NamedType namedType) {
        paramType = paramTypes.computeIfAbsent(namedType, _ -> otherParamType);
      }
      if (!isAssignable(paramType, otherParamType)) return false;
    }
    return true;
  }

  private static boolean structIsAssignable(StructType dest, Type source) {
    var structType = asStructType(source);
    if (structType.isEmpty()) return false;

    var other = structType.get();
    if (!dest.isRow()
        && (!isSynthetic(dest) || !isSynthetic(other))
        && !dest.name().equals(other.name())) {
      return false;
    }

    var otherFieldTypes = new HashMap<>(other.memberTypes());
    for (var entry : dest.memberTypes().entrySet()) {
      var name = entry.getKey();
      var type = entry.getValue();
      var otherType = otherFieldTypes.remove(name);
      if (otherType == null || !isAssignable(type, otherType)) {
        return false;
      }
    }
    return dest.isRow() || otherFieldTypes.isEmpty();
  }

  private static boolean isSynthetic(StructType st) {
    return st.name() instanceof com.pentlander.sasquach.name.StructName.SyntheticName;
  }

  private static boolean sumIsAssignable(SumType dest, Type source) {
    if (source instanceof SumType other) {
      for (int i = 0; i < dest.types().size(); i++) {
        if (!isAssignable(dest.types().get(i), other.types().get(i))) {
          return false;
        }
      }
      return true;
    }
    return dest.types().stream().anyMatch(type -> isAssignable(type, source));
  }

  /**
   * Cast a type to a struct if possible.
   */
  public static Optional<StructType> asStructType(Type type) {
    return switch (type) {
      case StructType structType -> Optional.of(structType);
      case ResolvedNamedType resolvedNamedType -> asStructType(resolvedNamedType.type());
      case TypeVariable typeVariable ->
          typeVariable.resolvedType().flatMap(Types::asStructType);
      default -> Optional.empty();
    };
  }

  public static <T extends Type> Optional<T> asType(Class<T> clazz, Type type) {
    return switch (type) {
      case ResolvedNamedType resolvedNamedType -> asType(clazz, resolvedNamedType.type());
      case TypeVariable typeVariable -> typeVariable.resolvedType().flatMap(t -> asType(clazz, t));
      default -> {
        if (clazz.isInstance(type)) {
          yield Optional.of(clazz.cast(type));
        } else {
          yield Optional.empty();
        }
      }
    };
  }

  public static Optional<FunctionType> asFunctionType(Type type) {
    return switch (type) {
      case FunctionType funcType -> Optional.of(funcType);
      case ResolvedNamedType resolvedNamedType -> asFunctionType(resolvedNamedType.type());
      case TypeVariable typeVariable -> asFunctionType(typeVariable.resolvedType().orElseThrow());
      default -> Optional.empty();
    };
  }

  public static String typeWithArgsToString(String typeName, Collection<Type> typeArgs) {
    var typeArgString = !typeArgs.isEmpty() ? typeArgs.stream()
        .map(Type::toPrettyString)
        .collect(Collectors.joining(", ", "[", "]")) : "";
    return typeName + typeArgString;
  }

  public static String typeWithParamsToString(String typeName, Collection<TypeParameter> typeParams) {
    var typeArgString = !typeParams.isEmpty() ? typeParams.stream()
        .map(TypeParameter::toPrettyString)
        .collect(Collectors.joining(", ", "[", "]")) : "";
    return typeName + typeArgString;
  }

  @Nullable
  public static Type reify(@Nullable Type type) {
    return switch (type) {
      case ResolvedNamedType resolvedNamedType -> reify(resolvedNamedType.type());
      case TypeVariable typeVariable -> reify(typeVariable.resolvedType().orElseThrow());
      case null -> null;
      default -> type;
    };
  }

  public static ClassDesc classDesc(Class<?> clazz) {
    return clazz.describeConstable().orElseThrow();
  }

  static Map<UnqualifiedTypeName, Type> typeParamsToUniversal(List<TypeParameterNode> typeAlias) {
    return typeParams(typeAlias, TypeParameterNode::toUniversal);
  }

  static Map<UnqualifiedTypeName, Type> typeParams(Collection<TypeParameterNode> typeParams,
      java.util.function.Function<TypeParameterNode, Type> paramFunc) {
    return typeParams.stream().collect(toMap(TypeParameterNode::name, paramFunc));
  }
}
