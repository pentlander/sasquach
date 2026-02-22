package com.pentlander.sasquach.type;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Centralized type compatibility checks. This is a read-only query — it does not resolve
 * type variables. For type variable resolution, use {@link TypeUnifier#unify}.
 */
public final class Types {
  private Types() {}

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
      case ArrayType at -> s instanceof ArrayType sat
          && isAssignable(at.elementType(), sat.elementType());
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
    if (source instanceof ClassType ct && dest.typeClass().isAssignableFrom(ct.typeClass())) {
      var typeParams = dest.typeClass().getTypeParameters();
      var otherTypeParams = ct.typeClass().getTypeParameters();
      if (typeParams.length == 0 && otherTypeParams.length == 0) {
        return true;
      } else if (typeParams.length != otherTypeParams.length) {
        return false;
      } else if (dest.typeArguments().size() != ct.typeArguments().size()) {
        return false;
      }

      for (int i = 0; i < typeParams.length; i++) {
        if (!isAssignable(dest.typeArguments().get(i), ct.typeArguments().get(i))) {
          return false;
        }
      }
      return true;
    } else if (source instanceof BuiltinType bt) {
      return dest.typeClass().isAssignableFrom(bt.typeClass());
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
    var structType = TypeUtils.asStructType(source);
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
}
