package com.pentlander.sasquach.type;

import static java.util.Objects.requireNonNull;

import com.pentlander.sasquach.BasicError;
import com.pentlander.sasquach.RangedErrorList;
import com.pentlander.sasquach.RangedErrorList.Builder;
import com.pentlander.sasquach.ast.ModuleDeclaration;
import com.pentlander.sasquach.ast.expression.LocalFunctionCall;
import com.pentlander.sasquach.ast.expression.LocalVariable;
import com.pentlander.sasquach.ast.expression.NamedFunction;
import com.pentlander.sasquach.ast.expression.VarReference;
import com.pentlander.sasquach.name.QualifiedModuleName;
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
    // and its fields are merged into the module
    struct.spreads().forEach(spreadExpr -> {
      var resolver = new MemberScopedTypeResolver(nameResolutionResult, modScopedTypes);
      var result = resolver.checkSpreadExpression(spreadExpr);
      errors.addAll(result.errors());
      if (result.getType() instanceof StructType spreadStructType) {
        for (var entry : spreadStructType.memberTypes().entrySet()) {
          var existing = fieldTypes.put(entry.getKey(), entry.getValue());
          if (existing != null) {
            errors.add(new BasicError(
                "Duplicate field '%s' — already defined in module".formatted(entry.getKey()),
                spreadExpr.range()));
          }
        }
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
        .range(struct.range());

    thisStructType = new StructType(struct.name(), fieldTypes);
    return thisStructType;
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
