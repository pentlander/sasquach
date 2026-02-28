package com.pentlander.sasquach.type;

import static com.pentlander.sasquach.Preconditions.checkNotInstanceOf;

import com.pentlander.sasquach.name.UnqualifiedName;
import com.pentlander.sasquach.type.StructType.RowModifier.NamedRow;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Resolves type parameters by unifying type variables with concrete types.
 */
public class TypeUnifier {
  private final TypeVariableFactory typeVarFactory;

  public TypeUnifier(TypeVariableFactory typeVarFactory) {
    this.typeVarFactory = typeVarFactory;
  }

  /**
   * Resolves the type by replacing any type variables in a parameterized type with a concrete one.
   */
  public Type resolve(Type type) {
    checkNotInstanceOf(type, NamedType.class, "named type must be resolved before unifying");

    if (type instanceof TypeNester paramType) {
      return switch (paramType) {
        case UniversalType universalType -> universalType;
        case TypeVariable typeVariable -> typeVariable.resolvedType().orElse(typeVariable);
        case FunctionType funcType -> {
          var params = funcType.parameters()
              .stream()
              .map(param -> param.mapType(this::resolve))
              .toList();
          var returnType = resolve(funcType.returnType());
          yield new FunctionType(
              params,
              funcType.typeParameters(),
              returnType);
        }
        case StructType structType -> {
          var fieldTypes = new LinkedHashMap<UnqualifiedName, Type>();
          structType.memberTypes()
              .forEach((name, fieldType) -> fieldTypes.put(name, resolve(fieldType)));

          var remainingMods = new java.util.ArrayList<StructType.RowModifier>();
          for (var mod : structType.rowModifiers()) {
            if (mod instanceof NamedRow(Type rowType) && rowType instanceof TypeVariable typeVar) {
              var rowStruct = typeVar.resolvedType().flatMap(Types::asStructType);
              if (rowStruct.isPresent()) {
                // Row variable resolved — merge fields and drop the modifier
                for (var entry : rowStruct.get().memberTypes().entrySet()) {
                  var fieldName = entry.getKey();
                  var fieldType = resolve(entry.getValue());
                  var existing = fieldTypes.get(fieldName);
                  if (existing != null && !Types.isAssignable(existing, fieldType)) {
                    throw new UnificationException(existing, fieldType);
                  }
                  fieldTypes.put(fieldName, fieldType);
                }
              } else {
                // Row variable not yet resolved — keep the modifier
                remainingMods.add(mod);
              }
            } else {
              remainingMods.add(mod);
            }
          }
          yield new StructType(
              structType.name(),
              structType.typeParameters(),
              fieldTypes, remainingMods);
        }
        case ResolvedModuleNamedType namedType ->
            new ResolvedModuleNamedType(
                namedType.name(),
                resolve(namedType.typeArgs()),
                resolve(namedType.type()));
        case ResolvedLocalNamedType namedType -> new ResolvedLocalNamedType(namedType.name(),
            resolve(namedType.typeArgs()),
            resolve(namedType.type()));
        case ClassType classType ->
            new ClassType(classType.typeClass(), resolve(classType.typeArguments()));
        case SumType sumType -> new SumType(
            sumType.qualifiedTypeName(),
            sumType.typeParameters(),
            sumType.types().stream().map(this::resolve).map(VariantType.class::cast).toList());
        case ArrayType arrayType -> new ArrayType(resolve(arrayType.elementType()));
      };
    }
    return type;
  }

  private List<Type> resolve(List<Type> types) {
    return types.stream().map(this::resolve).toList();
  }

  /**
   * Unifies a the destination type with the soure type.
   */
  public void unify(Type destType, Type sourceType) {
    checkNotInstanceOf(
        destType,
        NamedType.class,
        "named destType must be resolved before unifying");
    checkNotInstanceOf(sourceType,
        NamedType.class,
        "named sourceType must be resolved before unifying");

    if (destType instanceof ResolvedNamedType resolvedNamedType) {
      destType = resolvedNamedType.type();
    }

    if (sourceType instanceof ResolvedNamedType resolvedNamedType) {
      sourceType = resolvedNamedType.type();
    }

    if (destType instanceof TypeNester destParamType) {
      unify(destParamType, resolve(sourceType));
      return;
    } else if (sourceType instanceof TypeNester sourceParamType) {
      unify(sourceParamType, resolve(destType));
      return;
    }

    // Only leaf types (BuiltinType, etc.) reach here
    var resolvedDestType = resolve(destType);
    if (!Types.isAssignable(sourceType, resolvedDestType)) {
      throw new UnificationException(destType, sourceType);
    }
  }

  private void unifyTypeVariable(TypeVariable typeVar, Type sourceType) {
    if (sourceType instanceof TypeVariable otherVar) {
      if (typeVar.resolvedType().isPresent() && otherVar.resolvedType().isPresent()) {
        // Both resolved — check they agree
        unify(typeVar.resolvedType().get(), otherVar.resolvedType().get());
      } else if (otherVar.resolvedType().isPresent()) {
        // Other has a type, link this to it
        typeVar.linkTo(otherVar);
      } else {
        // This has a type (or neither does), link other to this
        otherVar.linkTo(typeVar);
      }
    } else if (typeVar.resolvedType().isPresent()) {
      // Already resolved — check compatibility
      if (!Types.isAssignable(typeVar.resolvedType().get(), sourceType)) {
        throw new UnificationException(typeVar, sourceType, typeVar.resolvedType().get());
      }
    } else {
      typeVar.resolve(sourceType);
    }
  }

  private void unify(TypeNester destType, Type sourceType) {
    switch (destType) {
      case UniversalType universalType when sourceType instanceof UniversalType -> {
        if (!Types.isAssignable(universalType, sourceType)) {
          throw new UnificationException(destType, sourceType);
        }
      }
      case UniversalType _ when sourceType instanceof ClassType classType -> {
        if (!classType.typeClass().equals(Object.class)) {
          throw new UnificationException(destType, sourceType);
        }
      }
      case TypeVariable typeVar -> unifyTypeVariable(typeVar, sourceType);
      case FunctionType destFuncType when sourceType instanceof FunctionType sourceFuncType -> {
        // If either side has rank-2 type parameters (fn[R](...)) that still contain
        // UniversalType references, freshen them into fresh TypeVariables before unifying.
        // Skip if convertUniversals already replaced them with TypeVariables.
        var effectiveDest = destFuncType;
        var effectiveSource = sourceFuncType;
        if (needsFreshening(destFuncType)) {
          effectiveDest = freshenFunctionType(destFuncType);
        }
        if (needsFreshening(sourceFuncType)) {
          effectiveSource = freshenFunctionType(sourceFuncType);
        }

        var paramCount = effectiveDest.parameterTypes().size();
        if (paramCount != effectiveSource.parameterTypes().size()) {
          throw new UnificationException(destType, sourceType);
        }

        for (int i = 0; i < paramCount; i++) {
          var destParamType = effectiveDest.parameterTypes().get(i);
          var sourceParamType = effectiveSource.parameterTypes().get(i);
          unify(destParamType, sourceParamType);
        }
        unify(effectiveDest.returnType(), effectiveSource.returnType());
      }
      case StructType destStructType when sourceType instanceof StructType sourceStructType -> {
        var sourceFieldTypes = new LinkedHashMap<>(sourceStructType.memberTypes());
        var destFieldTypes = new LinkedHashMap<>(destStructType.memberTypes());
        destStructType.memberTypes().forEach((fieldName, destFieldType) -> {
          var sourceFieldType = sourceFieldTypes.remove(fieldName);
          if (!sourceStructType.isRow() && sourceFieldType == null) {
            throw new UnificationException(destType, sourceType);
//          } else if (!sourceStructType.isRow()) {
          } else if (sourceFieldType != null) {
            destFieldTypes.remove(fieldName);
            unify(destFieldType, sourceFieldType);
          }
        });

        if (!sourceFieldTypes.isEmpty()) {
          for (var mod : destStructType.rowModifiers()) {
            if (mod instanceof NamedRow(TypeVariable typeVar)) {
              var structType = StructType.synthetic(sourceFieldTypes);
              unifyTypeVariable(typeVar, structType);
              break;
            }
          }
        }
        if (!destFieldTypes.isEmpty()) {
          for (var mod : sourceStructType.rowModifiers()) {
            if (mod instanceof NamedRow(TypeVariable typeVar)) {
              var structType = StructType.synthetic(destFieldTypes);
              unifyTypeVariable(typeVar, structType);
              break;
            }
          }
        }
      }
      case SumType destSumType when sourceType instanceof SumType sourceSumType
          && destSumType.qualifiedTypeName().equals(sourceSumType.qualifiedTypeName()) -> {
        for (int i = 0; i < destSumType.types().size(); i++) {
          var destVariantType = destSumType.types().get(i);
          var sourceVariantType = sourceSumType.types().get(i);
          unify(destVariantType, sourceVariantType);
        }
      }
      case SumType destSumType when sourceType instanceof SingletonType sourceSingletonType ->
          destSumType.types()
              .stream()
              .filter(t -> Types.isAssignable(t, sourceSingletonType))
              .findFirst()
              .orElseThrow(() -> new UnificationException(destType, sourceType));
      case StructType destStructType when sourceType instanceof SumType sourceSumType -> {
        var matchingVariant = sourceSumType.types()
            .stream()
            .filter(t -> Types.isAssignable(t, destStructType))
            .findFirst()
            .orElseThrow(() -> new UnificationException(destType, sourceType));
        unify(destStructType, matchingVariant);
      }
      case SumType destSumType when sourceType instanceof StructType sourceStructType -> {
        var matchingVariant = destSumType.types()
            .stream()
            .filter(t -> Types.isAssignable(t, sourceStructType))
            .findFirst()
            .orElseThrow(() -> new UnificationException(destType, sourceType));
        unify(matchingVariant, sourceStructType);
      }
      case ArrayType destArrayType when sourceType instanceof ArrayType(Type elementType) ->
          unify(destArrayType.elementType(), elementType);
      case ClassType destClassType when sourceType instanceof ClassType sourceClassType -> {
        for (int i = 0; i < destClassType.typeArguments().size(); i++) {
          var destArgType = destClassType.typeArguments().get(i);
          var sourceArgType = sourceClassType.typeArguments().get(i);
          unify(destArgType, sourceArgType);
        }
      }
      case ClassType destClassType when sourceType instanceof BuiltinType -> {
        if (!Types.isAssignable(destClassType, sourceType)) {
          throw new UnificationException(destType, sourceType);
        }
      }
      case ClassType destClassType when destClassType.typeClass().equals(Object.class) -> {
        // Pass if the dest class is Object. This handles the situation where a method accepts an
        // object without a generic param, e.g. Map::get
      }
      default -> {
        if (sourceType instanceof TypeVariable typeVar) {
          unifyTypeVariable(typeVar, destType);
        } else {
          throw new UnificationException(destType, sourceType);
        }
      }
    }
  }

  /**
   * Check if a function type has rank-2 type parameters that still need freshening.
   * Returns true if the function's type parameters have corresponding {@link UniversalType}
   * references in the body. If {@code convertUniversals} already replaced them with
   * {@link TypeVariable}s, this returns false.
   */
  private static boolean needsFreshening(FunctionType funcType) {
    if (funcType.typeParameters().isEmpty()) return false;
    var typeParamNames = funcType.typeParameters().stream()
        .map(tp -> tp.name().toString())
        .collect(java.util.stream.Collectors.toSet());
    return containsUniversal(funcType.returnType(), typeParamNames)
        || funcType.parameterTypes().stream().anyMatch(t -> containsUniversal(t, typeParamNames));
  }

  private static boolean containsUniversal(Type type, java.util.Set<String> names) {
    return switch (type) {
      case UniversalType ut -> names.contains(ut.name());
      case FunctionType ft -> ft.parameterTypes().stream().anyMatch(t -> containsUniversal(t, names))
          || containsUniversal(ft.returnType(), names);
      case StructType st -> st.memberTypes().values().stream().anyMatch(t -> containsUniversal(t, names));
      case ResolvedModuleNamedType rmt -> rmt.typeArgs().stream().anyMatch(t -> containsUniversal(t, names))
          || containsUniversal(rmt.type(), names);
      case ResolvedLocalNamedType rlt -> rlt.typeArgs().stream().anyMatch(t -> containsUniversal(t, names))
          || containsUniversal(rlt.type(), names);
      case ClassType ct -> ct.typeArguments().stream().anyMatch(t -> containsUniversal(t, names));
      case ArrayType at -> containsUniversal(at.elementType(), names);
      default -> false;
    };
  }

  /**
   * Freshen a function type's rank-2 type parameters. Replaces each {@link UniversalType}
   * corresponding to a type parameter with a fresh {@link TypeVariable}, so that unification
   * can instantiate them to concrete types.
   */
  private FunctionType freshenFunctionType(FunctionType funcType) {
    var substitution = new HashMap<String, TypeVariable>();
    for (var tp : funcType.typeParameters()) {
      substitution.put(tp.name().toString(), typeVarFactory.createEphemeral(tp.name().toString()));
    }
    var newParams = funcType.parameters().stream()
        .map(p -> p.mapType(t -> substitute(t, substitution)))
        .toList();
    var newReturn = substitute(funcType.returnType(), substitution);
    // Clear type parameters — they've been replaced by TypeVariables
    return new FunctionType(newParams, List.of(), newReturn);
  }

  /**
   * Recursively substitute {@link UniversalType} references with the corresponding types
   * from the substitution map.
   */
  private static Type substitute(Type type, Map<String, TypeVariable> substitution) {
    return switch (type) {
      case UniversalType ut -> {
        var replacement = substitution.get(ut.name());
        yield replacement != null ? replacement : ut;
      }
      case FunctionType ft -> new FunctionType(
          ft.parameters().stream().map(p -> p.mapType(t -> substitute(t, substitution))).toList(),
          ft.typeParameters(),
          substitute(ft.returnType(), substitution));
      case StructType st -> {
        var newFields = new LinkedHashMap<UnqualifiedName, Type>();
        st.memberTypes().forEach((name, fieldType) ->
            newFields.put(name, substitute(fieldType, substitution)));
        yield new StructType(st.name(), st.typeParameters(), newFields, st.rowModifiers());
      }
      case ResolvedModuleNamedType rmt -> new ResolvedModuleNamedType(
          rmt.name(),
          rmt.typeArgs().stream().map(t -> substitute(t, substitution)).toList(),
          substitute(rmt.type(), substitution));
      case ResolvedLocalNamedType rlt -> new ResolvedLocalNamedType(
          rlt.name(),
          rlt.typeArgs().stream().map(t -> substitute(t, substitution)).toList(),
          substitute(rlt.type(), substitution));
      case ClassType ct -> new ClassType(
          ct.typeClass(),
          ct.typeArguments().stream().map(t -> substitute(t, substitution)).toList());
      case SumType st -> new SumType(
          st.qualifiedTypeName(),
          st.typeParameters(),
          st.types().stream()
              .map(vt -> (VariantType) substitute(vt, substitution))
              .toList());
      case ArrayType at -> new ArrayType(substitute(at.elementType(), substitution));
      case TypeVariable tv -> tv; // Already a variable, don't substitute
      default -> type; // BuiltinType, etc.
    };
  }

  static class UnificationException extends RuntimeException {
    private final Type destType;
    private final Type sourceType;
    @Nullable private final Type resolvedDestType;

    UnificationException(Type destType, Type sourceType, @Nullable Type resolvedDestType) {
      super("Failed to unify types '%s' and '%s'".formatted(destType.toPrettyString(),
          sourceType.toPrettyString()));
      this.destType = destType;
      this.sourceType = sourceType;
      this.resolvedDestType = resolvedDestType;
    }

    UnificationException(Type destType, Type sourceType) {
      this(destType, sourceType, null);
    }

    public Type destType() {
      return destType;
    }

    public Type sourceType() {
      return sourceType;
    }

    public Optional<Type> resolvedDestType() {
      return Optional.ofNullable(resolvedDestType);
    }
  }
}
