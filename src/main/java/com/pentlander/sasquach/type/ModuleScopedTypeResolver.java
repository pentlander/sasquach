package com.pentlander.sasquach.type;

import static java.util.Objects.requireNonNull;

import com.pentlander.sasquach.BasicError;
import com.pentlander.sasquach.PackageName;
import com.pentlander.sasquach.Range;
import com.pentlander.sasquach.RangedErrorList;
import com.pentlander.sasquach.RangedErrorList.Builder;
import com.pentlander.sasquach.ast.ModuleDeclaration;
import com.pentlander.sasquach.ast.expression.Expression;
import com.pentlander.sasquach.ast.expression.LocalFunctionCall;
import com.pentlander.sasquach.ast.expression.LocalVariable;
import com.pentlander.sasquach.ast.expression.MemberFunctionCall;
import com.pentlander.sasquach.ast.expression.NamedFunction;
import com.pentlander.sasquach.ast.expression.VarReference;
import com.pentlander.sasquach.name.QualifiedModuleName;
import com.pentlander.sasquach.name.QualifiedTypeName;
import com.pentlander.sasquach.name.StructName;
import com.pentlander.sasquach.name.StructName.SyntheticName;
import com.pentlander.sasquach.name.UnqualifiedName;
import com.pentlander.sasquach.name.UnqualifiedTypeName;
import com.pentlander.sasquach.nameres.MemberScopedNameResolver.QualifiedFunction;
import com.pentlander.sasquach.nameres.MemberScopedNameResolver.ReferenceDeclaration.Local;
import com.pentlander.sasquach.nameres.MemberScopedNameResolver.ReferenceDeclaration.Module;
import com.pentlander.sasquach.nameres.MemberScopedNameResolver.ReferenceDeclaration.Singleton;
import com.pentlander.sasquach.nameres.MemberScopedNameResolver.VariantStructConstructor;
import com.pentlander.sasquach.nameres.NameResolutionResult;
import com.pentlander.sasquach.tast.TModuleDeclaration;
import com.pentlander.sasquach.tast.TNamedFunction;
import com.pentlander.sasquach.tast.expression.TModuleStruct;
import com.pentlander.sasquach.tast.expression.TModuleStruct.TypeDef;
import com.pentlander.sasquach.tast.expression.TModuleStructBuilder;
import com.pentlander.sasquach.tast.expression.TStruct.TField;
import com.pentlander.sasquach.type.ModuleScopedTypes.FuncCallType.LocalVar;
import java.lang.constant.ClassDesc;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import org.jspecify.annotations.Nullable;

public class ModuleScopedTypeResolver {
  private final NameResolutionResult nameResolutionResult;
  private final NamedTypeResolver namedTypeResolver;
  private final ModuleDeclaration moduleDecl;
  private final ModuleTypeProvider moduleTypeProvider;

  private final List<ResolvedFunctionType> nameResolvedFuncTypes = new ArrayList<>();
  private final TModuleStructBuilder typedStructBuilder = TModuleStructBuilder.builder();
  private final Map<StructTypeKey, StructName> structTypeNames = new LinkedHashMap<>();
  private final Builder errors = RangedErrorList.builder();

  private @Nullable StructType thisStructType;


  public ModuleScopedTypeResolver(NameResolutionResult nameResolutionResult,
      ModuleDeclaration moduleDeclaration, ModuleTypeProvider moduleTypeProvider) {
    this.nameResolutionResult = nameResolutionResult;
    this.namedTypeResolver = new NamedTypeResolver(nameResolutionResult);
    this.moduleDecl = moduleDeclaration;
    this.moduleTypeProvider = moduleTypeProvider;
  }

  public StructType resolveModuleType() {
    var struct = moduleDecl.struct();
    var fieldTypes = new LinkedHashMap<UnqualifiedName, Type>();
    var typedFields = new ArrayList<TField>();

    struct.typeStatements().forEach(typeAlias -> {
      // Add the types of all the sum type nodes.
      var typeArgs = Types.typeParamsToUniversal(typeAlias.typeParameterNodes());
      var resolvedAliasType = namedTypeResolver.resolveNames(typeAlias, typeArgs);
      switch (resolvedAliasType) {
        case SumType sumType -> {
          for (var variantType : sumType.types()) {
            var name = variantType.name().simpleName().toName();
            var funcType = variantType.constructorType(sumType);
            fieldTypes.put(name, funcType);
          }
        }
        case StructType structType -> {
          var name = structType.name().simpleName().toName();
          fieldTypes.put(name, structType.constructorType());
        }
        default -> {}
      }
    });
    struct.functions().forEach(func -> {
      var funcSig = func.functionSignature();
      var funcTypeParams = Types.typeParamsToUniversal(funcSig.typeParameterNodes());
      var funcType = namedTypeResolver.resolveNames(funcSig.type(),
          funcTypeParams,
          func.range());
      fieldTypes.put(func.name(), funcType);

      nameResolvedFuncTypes.add(new ResolvedFunctionType(func, funcType));
    });

    var modScopedTypes = new ResolverModuleScopedTypes();
    struct.fields().forEach(field -> {
      var resolver = new MemberScopedTypeResolver(nameResolutionResult, modScopedTypes);
      var result = resolver.checkField(field);
      typedFields.add((TField) result.getTypedMember());
      errors.addAll(result.errors());
    });

    // Resolve module spreads — each spread expression must evaluate to a struct type,
    // and its fields are merged into the module.
    // Derive spreads (..Trait.derive[T]()) are detected and produce DerivedFunc entries.
    var derivedFunctions = new ArrayList<TModuleStruct.DerivedFunc>();
    struct.spreads().forEach(spreadExpr -> {
      var resolver = new MemberScopedTypeResolver(nameResolutionResult, modScopedTypes);
      var result = resolver.checkSpreadExpression(spreadExpr);
      errors.addAll(result.errors());
      if (result.type() instanceof StructType spreadStructType) {
        // Detect derive pattern BEFORE merging — validation needs the pre-merge state
        var deriveFuncs = detectDeriveSpread(spreadExpr, spreadStructType, fieldTypes);
        boolean isDerive = !deriveFuncs.isEmpty();

        for (var entry : spreadStructType.memberTypes().entrySet()) {
          var existing = fieldTypes.put(entry.getKey(), entry.getValue());
          if (existing != null) {
            // Derive-on-derive duplicates are fine (e.g. equals for Point then
            // equals for Line). But derive-on-handwritten IS an error.
            boolean existingFromPriorDerive = derivedFunctions.stream()
                .anyMatch(df -> df.functionName().equals(entry.getKey()));
            if (!isDerive || !existingFromPriorDerive) {
              errors.add(new BasicError(
                  "Duplicate field '%s' — already defined in module".formatted(entry.getKey()),
                  spreadExpr.range()));
            }
          }
        }

        derivedFunctions.addAll(deriveFuncs);
      }
    });

    var typeDefs = struct.typeStatements().stream().map(stmt -> {
      var typeNode = stmt.typeNode();
      var typeParams = Types.typeParamsToUniversal(stmt.typeParameterNodes());
      var resolvedType = namedTypeResolver.resolveNames(typeNode, typeParams);
      return new TypeDef(resolvedType, stmt.range().sourcePath());
    }).toList();

    typedStructBuilder.name(struct.moduleName())
        .typeDefs(typeDefs)
        .fields(typedFields)
        .derivedFunctions(derivedFunctions)
        .range(struct.range());

    thisStructType = new StructType(struct.name(), fieldTypes);
    return thisStructType;
  }

  /**
   * Detect if a spread expression is a derive pattern: {@code ..Module.derive[T]()}.
   * If so, return DerivedFunc entries for each function in the spread's struct type.
   * Returns an empty list if not a derive pattern.
   */
  private List<TModuleStruct.DerivedFunc> detectDeriveSpread(Expression spreadExpr,
      StructType spreadStructType, LinkedHashMap<UnqualifiedName, Type> inProgressFields) {
    if (!(spreadExpr instanceof MemberFunctionCall mfc)) return List.of();
    if (!mfc.functionId().name().toString().equals("derive")) return List.of();
    if (mfc.typeArguments().isEmpty()) return List.of();

    // Get trait module name from the struct expression (e.g. "Eq" from Eq.derive[Person]())
    String traitName;
    if (mfc.structExpression() instanceof VarReference vr) {
      traitName = vr.name().toString();
    } else {
      return List.of();
    }

    // Resolve the target type from the type argument
    var targetTypeNode = mfc.typeArguments().getFirst();
    var resolvedTargetType = namedTypeResolver.resolveNames(targetTypeNode, Map.of());
    // Unwrap named type wrappers to get the underlying type
    var targetType = switch (resolvedTargetType) {
      case ResolvedModuleNamedType rmt -> rmt.type();
      case ResolvedLocalNamedType rlt -> rlt.type();
      default -> resolvedTargetType;
    };

    // Get field info from the target type
    if (!(targetType instanceof StructType targetStructType)) {
      // TODO: handle sum types in the future
      return List.of();
    }

    var memberTypes = targetStructType.memberTypes();
    var fieldNames = memberTypes.keySet().stream()
        .map(UnqualifiedName::toString)
        .toArray(String[]::new);

    // For each field, determine the provider module that has the trait function.
    // Validate at compile time that every field's type has the required function.
    var traitFuncNames = spreadStructType.memberTypes().keySet().stream()
        .map(UnqualifiedName::toString)
        .toList();

    var providerModules = new QualifiedModuleName[fieldNames.length];
    var fieldTypes = memberTypes.values().toArray(Type[]::new);
    for (int i = 0; i < fieldNames.length; i++) {
      var provider = getProviderModule(fieldTypes[i], traitFuncNames,
          inProgressFields, spreadExpr.range());
      if (provider == null) return List.of(); // error already reported
      providerModules[i] = provider;
    }

    // Create a DerivedFunc for each function in the spread struct type
    var result = new ArrayList<TModuleStruct.DerivedFunc>();
    for (var entry : spreadStructType.memberTypes().entrySet()) {
      if (entry.getValue() instanceof FunctionType ft) {
        result.add(new TModuleStruct.DerivedFunc(
            traitName, entry.getKey(), ft, targetType, fieldNames, providerModules));
      }
    }
    return result;
  }

  /**
   * Get the module class name that provides the trait functions for a given type.
   * For builtins (Int, String, etc.), returns their std module (e.g. "std/Int").
   * For named struct types, returns the parent module (e.g. "main/Geometry" for Geometry.Point).
   * Validates that the module actually has the required trait functions.
   * Returns null and reports an error if the type doesn't support the trait.
   */
  private static final PackageName STD_PACKAGE = new PackageName("std");

  @Nullable
  private QualifiedModuleName getProviderModule(Type type, List<String> traitFuncNames,
      LinkedHashMap<UnqualifiedName, Type> inProgressFields, Range range) {
    // Unwrap named type wrappers
    var unwrapped = switch (type) {
      case ResolvedModuleNamedType rmt -> rmt.type();
      case ResolvedLocalNamedType rlt -> rlt.type();
      default -> type;
    };
    var moduleName = switch (unwrapped) {
      case BuiltinType bt -> switch (bt) {
        case INT -> new QualifiedModuleName(STD_PACKAGE, "Int");
        case LONG -> new QualifiedModuleName(STD_PACKAGE, "Long");
        case FLOAT -> new QualifiedModuleName(STD_PACKAGE, "Float");
        case DOUBLE -> new QualifiedModuleName(STD_PACKAGE, "Double");
        case BOOLEAN -> new QualifiedModuleName(STD_PACKAGE, "Boolean");
        case STRING -> new QualifiedModuleName(STD_PACKAGE, "String");
        case CHAR -> new QualifiedModuleName(STD_PACKAGE, "Char");
        case SHORT -> new QualifiedModuleName(STD_PACKAGE, "Short");
        case BYTE -> new QualifiedModuleName(STD_PACKAGE, "Byte");
        case VOID -> (QualifiedModuleName) null;
      };
      case StructType st when st.name() instanceof QualifiedTypeName qtn ->
          qtn.qualifiedModuleName();
      default -> null;
    };

    if (moduleName == null) {
      errors.add(new BasicError(
          "Cannot derive for field of type '%s' — no module provides the required functions"
              .formatted(unwrapped.toPrettyString()),
          range));
      return null;
    }

    // Validate the provider module has all the required trait functions.
    // For the current module, check the in-progress fields (resolves ordering
    // within a single module, e.g. derive Point before derive Line).
    StructType moduleType;
    if (moduleName.equals(moduleDecl.name())) {
      moduleType = new StructType(moduleDecl.name().toQualifiedTypeName(), inProgressFields);
    } else {
      moduleType = moduleTypeProvider.getModuleType(moduleName);
    }
    if (moduleType != null) {
      for (var funcName : traitFuncNames) {
        var ft = moduleType.fieldType(new UnqualifiedName(funcName));
        if (!(ft instanceof FunctionType)) {
              errors.add(new BasicError(
              "Type '%s' does not support '%s' — module '%s' has no '%s' function"
                  .formatted(unwrapped.toPrettyString(), funcName, moduleName, funcName),
              range));
          return null;
        }
      }
    }

    return moduleName;
  }

  public TypeResolutionResult resolveFunctions() {
    var modScopedTypes = new ResolverModuleScopedTypes();
    var typedFunctions = new ArrayList<TNamedFunction>();
    for (var func : nameResolvedFuncTypes) {
      try {
        var result = new MemberScopedTypeResolver(nameResolutionResult, modScopedTypes).checkFunc(func.func(), func.type());
        typedFunctions.add((TNamedFunction) result.getTypedMember());
        errors.addAll(result.errors());
      } catch (MemberScopedTypeResolver.TypeResolutionException e) {
        errors.add(new BasicError(
            "Failed to resolve types in function '%s'".formatted(func.func().name()),
            func.func().range()));
      }
    }

    var typedModuleDecl = new TModuleDeclaration(moduleDecl.id(),
        typedStructBuilder.functions(typedFunctions).build(),
        moduleDecl.range());
    var typedModules = Map.of(moduleDecl.id(), typedModuleDecl);
    return TypeResolutionResult.ofTypedModules(typedModules, errors.build());
  }

  public StructName getLiteralStructName(Map<UnqualifiedName, Type> memberTypes) {
    return structTypeNames.computeIfAbsent(StructTypeKey.from(memberTypes), _ -> {
      var unqualifiedName = new UnqualifiedTypeName(Integer.toString(structTypeNames.size()));
      return new SyntheticName(moduleDecl.name().qualifyInner(unqualifiedName));
    });
  }

  private record ResolvedFunctionType(NamedFunction func, FunctionType type) {}

  public class ResolverModuleScopedTypes implements ModuleScopedTypes {
    @Override
    public QualifiedModuleName getModuleName() {
      return moduleDecl.name();
    }
    @Override
    public StructType getThisType() {
      return requireNonNull(thisStructType);
    }

    @Override
    public StructName getLiteralStructName(Map<UnqualifiedName, Type> memberTypes) {
      return ModuleScopedTypeResolver.this.getLiteralStructName(memberTypes);
    }

    @Override
    public StructType getModuleType(QualifiedModuleName moduleName) {
      return moduleTypeProvider.getModuleType(moduleName);
    }

    @Override
    public FuncCallType getFunctionCallType(LocalFunctionCall funcCall) {
      var callTarget = nameResolutionResult.getLocalFunctionCallTarget(funcCall);
      return switch (callTarget) {
        case QualifiedFunction _, VariantStructConstructor _ -> new FuncCallType.Module();
        case LocalVariable localVar -> new LocalVar(localVar);
      };
    }

    @Override
    public VarRefType getVarReferenceType(VarReference varRef) {
      return switch (nameResolutionResult.getVarReference(varRef)) {
        case Local local -> new VarRefType.LocalVar(local.localVariable());
        case Module(var modDecl) ->
            new VarRefType.Module(modDecl.id(), moduleTypeProvider.getModuleType(modDecl.name()));
        case Singleton _ -> new VarRefType.Singleton();
      };
    }

  }

  private record StructTypeKey(List<Entry<UnqualifiedName, ClassDesc>> memberTypes) {
    static StructTypeKey from(Map<UnqualifiedName, Type> memberTypes) {
      var memberList = memberTypes.entrySet()
          .stream()
          .sorted(Entry.comparingByKey())
          .map(entry -> Map.entry(entry.getKey(), entry.getValue().classDesc()))
          .toList();
      return new StructTypeKey(memberList);
    }
  }
}
