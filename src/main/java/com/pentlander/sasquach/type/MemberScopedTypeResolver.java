package com.pentlander.sasquach.type;

import static com.pentlander.sasquach.Preconditions.checkNotInstanceOf;
import static com.pentlander.sasquach.Util.toSeqMap;
import static com.pentlander.sasquach.type.Types.reify;
import static java.util.Objects.requireNonNull;
import static java.util.function.Function.identity;
import static java.util.stream.Collectors.joining;
import static java.util.stream.Collectors.toList;
import static java.util.stream.Collectors.toMap;

import com.pentlander.sasquach.AbstractRangedError;
import com.pentlander.sasquach.BasicError;
import com.pentlander.sasquach.InternalCompilerException;
import com.pentlander.sasquach.Range;
import com.pentlander.sasquach.RangedError;
import com.pentlander.sasquach.RangedErrorList;
import com.pentlander.sasquach.RangedErrorList.Builder;
import com.pentlander.sasquach.Source;
import com.pentlander.sasquach.ast.Argument;
import com.pentlander.sasquach.ast.Branch;
import com.pentlander.sasquach.ast.Node;
import com.pentlander.sasquach.ast.Pattern;
import com.pentlander.sasquach.ast.Pattern.VariantStruct;
import com.pentlander.sasquach.ast.Pattern.VariantTuple;
import com.pentlander.sasquach.ast.expression.*;
import com.pentlander.sasquach.ast.expression.BinaryExpression.BooleanExpression;
import com.pentlander.sasquach.ast.expression.BinaryExpression.CompareExpression;
import com.pentlander.sasquach.ast.expression.BinaryExpression.MathExpression;
import com.pentlander.sasquach.ast.expression.Struct.Field;
import com.pentlander.sasquach.ast.id.Id;
import com.pentlander.sasquach.ast.typenode.TypeNode;
import com.pentlander.sasquach.name.QualifiedModuleName;
import com.pentlander.sasquach.name.UnqualifiedName;
import com.pentlander.sasquach.name.UnqualifiedTypeName;
import com.pentlander.sasquach.nameres.NameResolutionResult;
import com.pentlander.sasquach.tast.TBranch;
import com.pentlander.sasquach.tast.TFunctionParameter;
import com.pentlander.sasquach.tast.TFunctionSignature;
import com.pentlander.sasquach.tast.TNamedFunction;
import com.pentlander.sasquach.tast.TPattern.TSingleton;
import com.pentlander.sasquach.tast.TPattern.TVariantStruct;
import com.pentlander.sasquach.tast.TPattern.TVariantTuple;
import com.pentlander.sasquach.tast.TPatternVariable;
import com.pentlander.sasquach.tast.expression.*;
import com.pentlander.sasquach.tast.expression.TBasicFunctionCall.TArgs;
import com.pentlander.sasquach.tast.expression.TBasicFunctionCall.TCallTarget;
import com.pentlander.sasquach.tast.expression.TBinaryExpression.TBooleanExpression;
import com.pentlander.sasquach.tast.expression.TBinaryExpression.TCompareExpression;
import com.pentlander.sasquach.tast.expression.TBinaryExpression.TMathExpression;
import com.pentlander.sasquach.tast.expression.TForeignFunctionCall.Varargs;
import com.pentlander.sasquach.tast.expression.TStruct.TField;
import com.pentlander.sasquach.tast.expression.TVarReference.RefDeclaration;
import com.pentlander.sasquach.tast.expression.TVarReference.RefDeclaration.Local;
import com.pentlander.sasquach.type.FunctionType.Param;
import com.pentlander.sasquach.type.ModuleScopedTypes.FuncCallType;
import com.pentlander.sasquach.type.ModuleScopedTypes.VarRefType.LocalVar;
import com.pentlander.sasquach.type.ModuleScopedTypes.VarRefType.Module;
import com.pentlander.sasquach.type.ModuleScopedTypes.VarRefType.Singleton;
import com.pentlander.sasquach.type.TypeUnifier.UnificationException;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.GenericDeclaration;
import java.lang.reflect.WildcardType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

public class MemberScopedTypeResolver {
  private static final UnqualifiedName NAME_RECUR = new UnqualifiedName("recur");
  private final Map<Id, TLocalVariable> localVariables = new HashMap<>();
  private final Map<Expression, TypedExpression> typedExprs = new HashMap<>();
  private final TypeVariableFactory typeVarFactory = new TypeVariableFactory();
  private final TypeUnifier typeUnifier = new TypeUnifier(typeVarFactory);
  private final Builder errors = RangedErrorList.builder();
  private final NameResolutionResult nameResolutionResult;
  private final NamedTypeResolver namedTypeResolver;
  private final ModuleScopedTypes moduleScopedTypes;

  @Nullable private Node nodeResolving = null;
  @Nullable private Node currentNode = null;

  public MemberScopedTypeResolver(NameResolutionResult nameResolutionResult,
      ModuleScopedTypes moduleScopedTypes) {
    this.nameResolutionResult = nameResolutionResult;
    this.namedTypeResolver = new NamedTypeResolver(nameResolutionResult);
    this.moduleScopedTypes = moduleScopedTypes;
  }

  public TypeResolutionResult checkFunc(NamedFunction namedFunction, FunctionType functionType) {
    nodeResolving = namedFunction;
    try {
      var typedFunction = (TFunction) check(namedFunction.function(), functionType);
      checkUnresolvedTypeVars();
      return TypeResolutionResult.ofTypedMember(new TNamedFunction(namedFunction.id(),
          typedFunction), errors());
    } catch (InternalCompilerException e) {
      throw e;
    } catch (RuntimeException e) {
      throw new TypeResolutionException("Failed at node: " + currentNode, e);
    }
  }

  public TypeResolutionResult checkField(Field field) {
    nodeResolving = field;
    var type = infer(field.value());
    checkUnresolvedTypeVars();
    var typedField = new TField(field.id(), type);
    return TypeResolutionResult.ofTypedMember(typedField, errors());
  }

  public TypedExpression checkSpreadExpression(Expression expression) {
    nodeResolving = expression;
    var typedExpr = infer(expression);
    if (!(typedExpr.type() instanceof StructType)) {
      return addError(expression, new TypeMismatchError(
          "Expected spread expression to be type struct, found: '%s'".formatted(
              typedExpr.type().toPrettyString()), expression.range()));
    }
    return typedExpr;
  }

  private void checkUnresolvedTypeVars() {
    for (var typeVar : typeVarFactory.typeVars()) {
      if (typeVar.resolvedType().isEmpty()) {
        addError(new BasicError(
            "Unable to infer type variable '%s'".formatted(typeVar.typeNameStr()),
            typeVar.range()));
      }
    }
  }

  public RangedErrorList errors() {
    return errors.build().concat(namedTypeResolver.errors());
  }

  private <T extends ParameterizedType> T convertUniversals(T type, Node node) {
    var typeParams = type.typeParameters();
    Map<UnqualifiedTypeName, Type> typeParamToVar = typeParams.stream()
        .collect(toSeqMap(
            TypeParameter::name,
            param -> typeVariable(param.name().toString(), node)));
    return namedTypeResolver.resolveNames(type, typeParamToVar, node.range());
  }

  /**
   * Substitute universal type params with explicitly provided type arguments.
   * Used for calls like {@code Eq.derive[Person]()}.
   */
  private FunctionType convertExplicitTypeArgs(FunctionType type, List<TypeNode> typeArgNodes,
      Node node) {
    var typeParams = type.typeParameters();
    if (typeArgNodes.size() != typeParams.size()) {
      addError(new TypeMismatchError(
          "Expected %d type argument(s) but found %d".formatted(typeParams.size(), typeArgNodes.size()),
          node.range()));
      return convertUniversals(type, node);
    }
    Map<UnqualifiedTypeName, Type> typeParamToType = new LinkedHashMap<>();
    for (int i = 0; i < typeParams.size(); i++) {
      var resolvedType = namedTypeResolver.resolveNames(typeArgNodes.get(i), Map.of());
      typeParamToType.put(typeParams.get(i).name(), resolvedType);
    }
    return namedTypeResolver.resolveNames(type, typeParamToType, node.range());
  }

  private TypeVariable typeVariable(String name, Node context) {
    return typeVarFactory.create(name, context);
  }

  private static Type builtinOrClassType(Class<?> clazz, List<Type> typeArgs) {
    //noinspection ConstantValue
    if (clazz.componentType() != null) {
      return new ArrayType(builtinOrClassType(clazz.componentType(), typeArgs));
    }
    return Arrays.stream(BuiltinType.values())
        .filter(type -> type.typeClass().equals(clazz))
        .findFirst()
        .map(Type.class::cast)
        .orElseGet(() -> new ClassType(clazz, typeArgs));
  }

  private TypedExpression check(Expression expr, Type expectedType) {
    checkNotInstanceOf(expectedType, NamedType.class, "type must be resolved");

    return switch (expr) {
      // Check that the function matches the given type
      case Function func when expectedType instanceof FunctionType funcType -> {
        List<TFunctionParameter> funcParams = new ArrayList<>();
        // TODO need to include type args from parent if this is a nested func
        var funcSig = func.functionSignature();
        var typeArgs = Types.typeParams(funcSig.typeParameterNodes(), TypeParameterNode::toUniversal);
        for (int i = 0; i < func.parameters().size(); i++) {
          var param = funcSig.parameters().get(i);
          var paramType = param.type()
              .map(t -> namedTypeResolver.resolveNames(t, typeArgs, param.range()))
              .orElseGet(() -> typeVariable(param.name().toString(), param));
          var expectedParamType = funcType.parameterTypes().get(i);
          typeUnifier.unify(paramType, expectedParamType);

          var typedVar = new TFunctionParameter(param.id(), expectedParamType, param.range());
          funcParams.add(typedVar);
          putLocalVarType(param, typedVar);
        }

        var typedExpr = check(func.expression(), funcType.returnType());
        memoizeExpr(func, typedExpr);
        var typedFuncSig = new TFunctionSignature(funcParams,
            func.typeParameters(),
            funcType.returnType(),
            func.range());
        var captures = nameResolutionResult.getFunctionCaptures(func)
            .stream()
            .map(this::getLocalVar)
            .map(Optional::orElseThrow)
            .toList();
        yield new TFunction(typedFuncSig, typedExpr, captures);
      }
      // When checking something that looks like literal Integer annotated with a different int-like
      // type, convert the literal to be the type it's checking against
      case Value(var valueType, var value, var range) when valueType == BuiltinType.INT
          && expectedType instanceof BuiltinType builtinType && builtinType.isIntegerLike() ->
          new Value(builtinType, value, range);
      // Same as above but for Double
      case Value(var valueType, var value, var range) when valueType == BuiltinType.DOUBLE
          && expectedType instanceof BuiltinType builtinType && builtinType.isDoubleLike() ->
          new Value(builtinType, value, range);
      default -> switch (expectedType) {
        case ResolvedNamedType resolvedType -> check(expr, resolvedType.type());
        default -> {
          var typedExpr = infer(expr);
          try {
            typeUnifier.unify(typedExpr.type(), expectedType);
            yield typedExpr;
          } catch (UnificationException e) {
            // Suppress cascading errors when either type is already unknown from a prior error
            if (typedExpr.type() instanceof UnknownType || expectedType instanceof UnknownType) {
              yield typedExpr;
            }
            yield addError(
                expr,
                new TypeUnificationError(e.sourceType(),
                    e.destType(),
                    e.resolvedDestType().orElse(null),
                    expr.range(),
                    e));
          }
        }
      };
    };
  }

  TypedExpression infer(Expression expr) {
    currentNode = expr;
    var memoizedTypedExpr = typedExprs.get(expr);
    if (memoizedTypedExpr != null) {
      return memoizedTypedExpr;
    }

    TypedExpression typedExpr = switch (expr) {
      case Value value -> value;
      case VariableDeclaration varDecl -> {
        TypedExpression tExpr;
        var typeAnnotation = varDecl.typeAnnotation();
        if (typeAnnotation != null) {
          var type = namedTypeResolver.resolveNames(typeAnnotation, Map.of());
          tExpr = check(varDecl.expression(), type);
        } else {
          tExpr = infer(varDecl.expression());
        }
        var localVar = new TVariableDeclaration(varDecl.id(), tExpr, varDecl.range());
        putLocalVarType(varDecl, localVar);
        yield localVar;
      }
      case VarReference varRef -> resolveVarReference(varRef);
      case BinaryExpression binExpr -> {
        var left = binExpr.left();
        var right = binExpr.right();
        var leftTypedExpr = infer(left);
        var rightTypedExpr = check(right, leftTypedExpr.type());

        yield switch (binExpr) {
          case CompareExpression b ->
              new TCompareExpression(b.operator(), leftTypedExpr, rightTypedExpr, b.range());
          case MathExpression b ->
              new TMathExpression(b.operator(), leftTypedExpr, rightTypedExpr, b.range());
          case BooleanExpression b ->
              new TBooleanExpression(b.operator(), leftTypedExpr, rightTypedExpr, b.range());
        };
      }
      case ArrayValue arrayVal -> {
        var elemType = arrayVal.elementType();
        var typedExprs = arrayVal.expressions()
            .stream()
            .map(arrayExpr -> check(arrayExpr, elemType))
            .toList();
        yield new TArrayValue(arrayVal.type(), typedExprs, arrayVal.range());
      }
      case Block block -> {
        var tExprs = new ArrayList<TypedExpression>(block.expressions().size());
        // Loop instead of stream for easier debugger stepping
        for (var blockExpr : block.expressions()) {
          tExprs.add(infer(blockExpr));
        }
        yield new TBlock(tExprs, block.range());
      }
      case MemberAccess fieldAccess -> resolveFieldAccess(fieldAccess);
      case ForeignFieldAccess foreignFieldAccess -> resolveForeignFieldAccess(foreignFieldAccess);
      case FunctionCall funcCall -> resolveFunctionCall(funcCall);
      case IfExpression ifExpr -> resolveIfExpression(ifExpr);
      case PrintStatement(var pExpr, var pRange) -> new TPrintStatement(infer(pExpr), pRange);
      case Struct struct -> resolveStruct(struct);
      case Recur recur -> {
        var recurPoint = nameResolutionResult.getRecurPoint(recur);
        yield switch (recurPoint) {
          case Function func -> {
            var funcType = convertUniversals((FunctionType) infer(func).type(), func);
            var typedExprs = checkFuncArgTypes(NAME_RECUR,
                recur.arguments(),
                funcType.parameterTypes(),
                recur.range());
            var typedFunc = (TFunction) infer(func);
            yield new TRecur(typedFunc.parameters(),
                typedExprs,
                typeUnifier.resolve(funcType.returnType()),
                recur.range());
          }
          case Loop loop -> {
            var typedVarDecls = loop.varDeclarations()
                .stream()
                .map(variableDeclaration -> (TVariableDeclaration) infer(variableDeclaration))
                .toList();
            var typedExprs = checkFuncArgTypes(NAME_RECUR,
                recur.arguments(),
                typedVarDecls.stream().map(TVariableDeclaration::variableType).toList(),
                recur.range());
            yield new TRecur(typedVarDecls,
                typedExprs,
                typeUnifier.resolve(typeVariable("Loop", loop)),
                recur.range());
          }
        };
      }
      case Loop loop -> {
        var typedExprs = loop.varDeclarations()
            .stream()
            .map(this::infer)
            .map(TVariableDeclaration.class::cast)
            .toList();

        yield new TLoop(typedExprs, infer(loop.expression()), loop.range());
      }
      // Should only infer anonymous function, not ones defined at the module level
      case Function func -> {
        var paramTypes = func.parameters().stream().map(param -> {
          Type paramType;
          var typeNode = param.typeNode();
          if (typeNode != null) {
            paramType = namedTypeResolver.resolveNames(typeNode, Map.of());
          } else {
            paramType = typeVariable(param.name().toString(), param);
          }
          var typedParam = new TFunctionParameter(param.id(), paramType, param.range());
          putLocalVarType(param, typedParam);
          return typedParam;
        }).toList();
        var typedBodyExpr = infer(func.expression());
        var typedFuncSig = new TFunctionSignature(paramTypes,
            func.typeParameters(),
            typedBodyExpr.type(),
            func.range());
        var captures = nameResolutionResult.getFunctionCaptures(func)
            .stream()
            .map(this::getLocalVar)
            .map(Optional::orElseThrow)
            .toList();
        yield new TFunction(typedFuncSig, typedBodyExpr, captures);
      }
      case PipeOperator applyOperator -> {
        var funcCall = applyOperator.toFunctionCall();
        yield new TApplyOperator(infer(funcCall), funcCall.range());
      }
      case Match match -> resolveMatch(match);
      case Not(var notExpr, var range) -> {
        var tExpr = check(notExpr, BuiltinType.BOOLEAN);
        yield new TNot(tExpr, range);
      }
      case Negate(var innerExpr, var range) -> {
        var tExpr = infer(innerExpr);
        yield new TNegate(tExpr, range);
      }
      case StringTemplate strTmpl -> {
        var typedExprs = strTmpl.expressions().stream()
            .map(e -> check(e, BuiltinType.STRING))
            .toList();
        yield new TStringTemplate(strTmpl.parts(), typedExprs, strTmpl.range());
      }
    };

    memoizeExpr(expr,
        requireNonNull(typedExpr, () -> "Null expression type for: %s".formatted(expr)));
    return typedExpr;
  }

  private TypedExpression resolveVarReference(VarReference varRef) {
    var name = varRef.name();
    var range = varRef.range();
    return switch (moduleScopedTypes.getVarReferenceType(varRef)) {
      case Module(var moduleId, var fieldType) ->
          new TVarReference(name, new RefDeclaration.Module(moduleId.moduleName()), fieldType, range);
      case LocalVar(var localVar) -> {
        var typedLocalVar = getLocalVar(localVar).orElseThrow(() -> new IllegalStateException(
            "Unable to find local: " + localVar));
        yield new TVarReference(name,
            new Local(typedLocalVar),
            typedLocalVar.variableType(), range);
      }
      case Singleton _ -> resolveMemberFunctionCall(
          thisExpr(varRef.range()),
          new LocalFunctionCall(varRef.id(), List.of(), varRef.range()));
    };
  }

  private List<TNamedFunction> typedFuncs(Struct struct) {
    return struct.functions().stream().map(func -> {
      var typedFunc = infer(func.function());
      return new TNamedFunction(func.id(), (TFunction) typedFunc);
    }).toList();
  }

  private TypedExpression resolveStruct(Struct struct) {
    return switch (struct) {
      case ModuleStruct s -> {
        var typedFunctions = typedFuncs(struct);
        var typedFields = struct.fields()
            .stream()
            .map(field -> new TField(field.id(), infer(field.value())))
            .toList();
        yield TModuleStructBuilder.builder()
            .name(s.moduleName())
            .typeDefs(List.of())
            .fields(typedFields)
            .functions(typedFunctions)
            .derivedFunctions(List.of())
            .range(s.range())
            .build();
      }
      // Literal structs have all of their fields inferred since they're not "based" on any
      // pre-existing type
      case LiteralStruct s -> {
        var typedFields = new ArrayList<TField>();
        var fieldTypes = new HashMap<UnqualifiedName, Type>();
        struct.fields()
            .forEach(field -> {
              var tExpr = infer(field.value());
              typedFields.add(new TField(field.id(), tExpr));
              fieldTypes.put(field.name(), tExpr.type());
            });
        struct.functions()
            .forEach(func -> {
              var function = func.function();
              var tExpr = infer(function);
              typedFields.add(new TField(func.id(), tExpr));

              var typeVarCount = new AtomicInteger();
              var paramMap = Types.typeParams(
                  function.typeParameters(),
                  _ -> new UniversalType(Integer.toString(typeVarCount.getAndIncrement())));
              var normalizeFuncType = namedTypeResolver.resolveNames(
                  tExpr.type(),
                  paramMap,
                  func.range());
              fieldTypes.put(func.name(), normalizeFuncType);
            });

        var spreads = s.spreads().stream().flatMap(spreadExpr -> {
          var tExpr = infer(spreadExpr);
          if (!(tExpr.type() instanceof StructType)) {
            addError(spreadExpr,
                new TypeMismatchError("Expected spread expression to be type struct, found: '%s'".formatted(
                    tExpr.type().toPrettyString()), spreadExpr.range()));
            return Stream.empty();
          }
          return Stream.of(tExpr);
        }).toList();

        var name = moduleScopedTypes.getLiteralStructName(fieldTypes);
        yield new TLiteralStruct(name, typedFields, spreads, s.range());
      }
      // Named structs need to have their field types checked against their type definition, similar
      // to functions.
      case NamedStruct namedStruct -> {
        var moduleRef = moduleRef(namedStruct.name().qualifiedModuleName(), namedStruct.range());
        yield resolveMemberFunctionCall(moduleRef, namedStruct.toFunctionCall());
      }
      case Tuple tuple -> {
        var typedFields = new ArrayList<TField>();
        struct.fields()
            .forEach(field -> {
              var tExpr = infer(field.value());
              typedFields.add(new TField(field.id(), tExpr));
            });
        yield new TTuple(typedFields, tuple.range());
      }
    };
  }

  private TVarReference moduleRef(QualifiedModuleName moduleName, Range range) {
    var moduleType = moduleScopedTypes.getModuleType(moduleName);
    return new TVarReference(moduleName.simpleName(), new RefDeclaration.Module(moduleName), moduleType, range);
  }

  private TypedExpression resolveIfExpression(IfExpression ifExpr) {
    var condExpr = check(ifExpr.condition(), BuiltinType.BOOLEAN);

    var typedTrueExpr = infer(ifExpr.trueExpression());
    var falseExpr = ifExpr.falseExpression();
    Type type;
    TypedExpression falseTypedExpr = null;
    if (falseExpr != null) {
      falseTypedExpr = check(falseExpr, typedTrueExpr.type());
      type = typedTrueExpr.type();
    } else {
      type = BuiltinType.VOID;
    }

    return new TIfExpression(condExpr, typedTrueExpr, falseTypedExpr, type, ifExpr.range());
  }

  private TypedExpression resolveMatch(Match match) {
    var typedExpr = infer(match.expr());
    if (reify(typedExpr.type()) instanceof SumType sumType) {
//      var convertedSumType = convertUniversals(sumType, match.range());
      // All the variants of the sum type with any type parameters already filled in
      var exprVariantTypes = sumType.types().stream().collect(toMap(Type::typeNameStr, identity()));
      var matchTypeNodes = nameResolutionResult.getMatchTypeNodes(match);
      List<Branch> branches = match.branches();
      var typedBranches = new ArrayList<TBranch>();
      Type returnType = null;
      for (int i = 0; i < branches.size(); i++) {
        var branch = branches.get(i);
        var typeNode = matchTypeNodes.get(i);
        var branchVariantTypeName = typeNode.typeNameStr();
        var variantType = requireNonNull(exprVariantTypes.remove(branchVariantTypeName));
        var typedPattern = switch (branch.pattern()) {
          case Pattern.Singleton singleton ->
              new TSingleton(singleton.id(), (SingletonType) variantType);
          case VariantTuple tuple -> {
            var tupleType = Types.asStructType(variantType).orElseThrow();
            var tupleMemberTypes = List.copyOf(tupleType.memberTypes().values());
            var typedPatternVars = new ArrayList<TPatternVariable>();
            for (int j = 0; j < tuple.bindings().size(); j++) {
              var binding = tuple.bindings().get(j);
              var fieldType = tupleMemberTypes.get(j);
              var typedVar = new TPatternVariable(binding.id(), fieldType);
              putLocalVarType(binding, typedVar);
              typedPatternVars.add(typedVar);
            }
            yield new TVariantTuple(tuple.id(),
                tupleType,
                typedPatternVars,
                tuple.range());
          }
          case VariantStruct struct -> {
            var structType = Types.asStructType(variantType).orElseThrow();
            var typedPatternVars = new ArrayList<TPatternVariable>();
            for (var binding : struct.bindings()) {
              var fieldType = requireNonNull(structType.fieldType(binding.id().name()));
              var typedVar = new TPatternVariable(binding.id(), fieldType);
              putLocalVarType(binding, typedVar);
              typedPatternVars.add(typedVar);
            }
            yield new TVariantStruct(struct.id(),
                structType,
                typedPatternVars,
                struct.range());
          }
        };

        // Infer the type of the first branch, check that the rest of the branches match the first
        TypedExpression branchTypedExpr;
        if (i == 0) {
          branchTypedExpr = infer(branch.expr());
          returnType = branchTypedExpr.type();
        } else {
          branchTypedExpr = check(branch.expr(), returnType);
        }
        typedBranches.add(new TBranch(typedPattern, branchTypedExpr, branch.range()));
      }

      if (!exprVariantTypes.isEmpty()) {
        return addError(match, new MatchNotExhaustive("Match is not exhaustive", match.range()));
      }

      return new TMatch(typedExpr, typedBranches, requireNonNull(returnType), match.range());
    } else {
      return addError(match,
          new TypeMismatchError("Type '%s' in match is not a sum type".formatted(typedExpr.toPrettyString()),
              match.expr().range()));
    }
  }

  private TypedExpression resolveFieldAccess(MemberAccess memberAccess) {
    var typedStructExpr = infer(memberAccess.expr());
    var structType = Types.asStructType(typedStructExpr.type());
    var fieldName = memberAccess.fieldName();

    if (structType.isPresent()) {
      var fieldType = structType.get().fieldType(fieldName);
      if (fieldType != null) {
        // TODO Maybe don't need all these checks if name resolution verifies there aren't conflicts
        if (fieldType instanceof FunctionType funcType && funcType.parameters().isEmpty() && funcType.returnType() instanceof SumType) {
          return resolveMemberFunctionCall(
              typedStructExpr,
              new LocalFunctionCall(memberAccess.id(), List.of(), memberAccess.range()));
        }
        return new TFieldAccess(typedStructExpr, memberAccess.id(), fieldType);
      } else {
        return addError(
            memberAccess,
            new TypeMismatchError("Type '%s' does not contain field '%s'".formatted(structType.get()
                .toPrettyString(), memberAccess.fieldName()), memberAccess.range()));
      }
    }

    return addError(memberAccess, new TypeMismatchError(
        "Can only access fields on struct types, found type '%s'".formatted(typedStructExpr.type().toPrettyString()),
        memberAccess.range()));
  }

  private TArgs checkFuncArgs(UnqualifiedName name, List<Argument> args,
      List<Param> params, Range range) {
    var paramTypes = params.stream().map(Param::type).toList();
    var typedExprs = checkFuncArgTypes(name, args, paramTypes, range);
    return new TArgs(typedExprs);
  }

  private List<TypedExpression> checkFuncArgTypes(UnqualifiedName name, List<Argument> args,
      List<Type> paramTypes, Range range) {
    // Handle mismatch between arg count and parameter count
    if (args.size() != paramTypes.size()) {
      var label = Character.isUpperCase(name.toString().charAt(0)) ? "Struct" : "Function";
      addError(new TypeMismatchError("%s '%s' expects %s %s but found %s".formatted(label, name,
          paramTypes.size(),
          paramTypes.size() == 1 ? "arg" : "args",
          args.size()), range));
      return List.of();
    }

    // Handle mismatch between arg types and parameter types
    var typedExprs = new ArrayList<TypedExpression>(args.size());
    for (int i = 0; i < args.size(); i++) {
      var arg = args.get(i);
      var paramType = paramTypes.get(i);
      typedExprs.add(check(arg.expression(), paramType));
    }

    return typedExprs;
  }

  /**
   * Like {@link #checkFuncArgTypes} but detects SAM conversions: when an arg is a closure literal
   * and the param type is a SAM interface, the closure is type-checked against the SAM method's
   * function type and wrapped in a {@link TSamConversion} node.
   */
  private List<TypedExpression> checkForeignFuncArgTypes(UnqualifiedName name, List<Argument> args,
      List<Type> paramTypes, Range range) {
    if (args.size() != paramTypes.size()) {
      var label = Character.isUpperCase(name.toString().charAt(0)) ? "Struct" : "Function";
      addError(new TypeMismatchError("%s '%s' expects %s %s but found %s".formatted(label, name,
          paramTypes.size(),
          paramTypes.size() == 1 ? "arg" : "args",
          args.size()), range));
      return List.of();
    }

    var typedExprs = new ArrayList<TypedExpression>(args.size());
    for (int i = 0; i < args.size(); i++) {
      var arg = args.get(i);
      var paramType = paramTypes.get(i);
      var argExpr = arg.expression();

      // SAM conversion: closure literal passed where a SAM interface is expected
      if (argExpr instanceof Function && paramType instanceof ClassType ct) {
        var samOpt = Types.findSamMethod(ct.typeClass());
        if (samOpt.isPresent()) {
          var sam = samOpt.get();
          var samFuncType = samMethodToFunctionType(ct, sam);
          var typedArg = check(argExpr, samFuncType);

          // The instantiated method type must use boxed types (generics can't hold primitives)
          var instantiatedReturnDesc = boxedClassDesc(samFuncType.returnType().classDesc());
          var instantiatedParamDescs = samFuncType.parameterTypes().stream()
              .map(t -> boxedClassDesc(t.classDesc()))
              .toArray(ClassDesc[]::new);
          var instantiatedMethodType = MethodTypeDesc.of(instantiatedReturnDesc, instantiatedParamDescs);
          // Erased type comes from the raw Method (e.g., ()Object for Callable<V>.call())
          var erasedReturnDesc = sam.getReturnType().describeConstable().orElseThrow();
          var erasedParamDescs = Arrays.stream(sam.getParameterTypes())
              .map(c -> c.describeConstable().orElseThrow())
              .toArray(ClassDesc[]::new);
          var erasedMethodType = MethodTypeDesc.of(erasedReturnDesc, erasedParamDescs);
          typedExprs.add(new TSamConversion(
              typedArg,
              ct.typeClass(),
              sam.getName(),
              erasedMethodType,
              instantiatedMethodType,
              ct,
              argExpr.range()));
          continue;
        }
      }

      typedExprs.add(check(argExpr, paramType));
    }
    return typedExprs;
  }

  /**
   * Convert a SAM method's signature to a {@link FunctionType}, resolving generic type parameters
   * through the concrete type arguments of the SAM interface's {@link ClassType}.
   * <p>For example, {@code Supplier<String>} with SAM method {@code T get()} yields
   * {@code FunctionType([], String)}.
   */
  private FunctionType samMethodToFunctionType(ClassType classType, java.lang.reflect.Method samMethod) {
    // Build a mapping from interface type param names → concrete type args
    // Reuse the TypeVariable instances already created by executableTypeParams (when the type args
    // are TypeVariables), so that unification during check() flows back correctly.
    var interfaceTypeParams = classType.typeClass().getTypeParameters();
    var concreteTypeArgs = classType.typeArguments();
    var typeVarMap = new HashMap<String, TypeVariable>();
    for (int i = 0; i < interfaceTypeParams.length && i < concreteTypeArgs.size(); i++) {
      var concreteArg = concreteTypeArgs.get(i);
      TypeVariable tv;
      if (concreteArg instanceof TypeVariable existingTv) {
        tv = existingTv;
      } else {
        tv = new TypeVariable(interfaceTypeParams[i].getName(), (Node) null);
        typeUnifier.unify(tv, concreteArg);
      }
      typeVarMap.put(interfaceTypeParams[i].getName(), tv);
    }

    var params = Arrays.stream(samMethod.getGenericParameterTypes())
        .map(t -> new FunctionType.Param(javaTypeToType(t, typeVarMap)))
        .toList();
    var returnType = javaTypeToType(samMethod.getGenericReturnType(), typeVarMap);
    return new FunctionType(params, List.of(), returnType);
  }

  private TypedExpression resolveMemberFunctionCall(
      TypedExpression structExpr, FunctionCall structFuncCall
  ) {
    var name = structFuncCall.name();
    var args = structFuncCall.arguments();
    var range = structFuncCall.range();
    var structType = Types.asStructType(structExpr.type());

    if (structType.isEmpty()) {
      return addError(structFuncCall, new TypeMismatchError(
          "Expected field access on type struct, found type '%s'".formatted(structExpr.toPrettyString()),
          structExpr.range()));
    }

    // need to replace existential types with actual types here
    var fieldType = structType.get().fieldType(name);
    if (fieldType instanceof FunctionType fieldFuncType) {
      // If explicit type arguments are provided, use them instead of creating TypeVariables
      var explicitTypeArgs = switch (structFuncCall) {
        case MemberFunctionCall mfc -> mfc.typeArguments();
        case LocalFunctionCall lfc -> lfc.typeArguments();
        default -> List.<TypeNode>of();
      };
      FunctionType funcType;
      if (!explicitTypeArgs.isEmpty()) {
        funcType = convertExplicitTypeArgs(fieldFuncType, explicitTypeArgs, structFuncCall);
      } else {
        funcType = convertUniversals(fieldFuncType, structFuncCall);
      }
      var typedFuncArgs = checkFuncArgs(name, args, funcType.parameters(), range);
      return new TBasicFunctionCall(TCallTarget.struct(structExpr),
          structFuncCall.functionId().name(),
          funcType,
          typedFuncArgs,
          typeUnifier.resolve(funcType.returnType()),
          range);
    }

    if (fieldType != null) {
      return addError(structFuncCall,
          new TypeMismatchError(("Field '%s' of type '%s' is not a function").formatted(
              name,
              fieldType.toPrettyString()), structFuncCall.functionId().range()));
    }

    return addError(structFuncCall,
        new TypeMismatchError(("No function '%s' found on struct of type '%s'").formatted(name,
            structType.get().toPrettyString()), structFuncCall.range()));
  }

  private TypedExpression thisExpr(Range range) {
    if (nodeResolving instanceof NamedFunction func && func.name().equals(new UnqualifiedName("mainStatic"))) {
      var moduleName = moduleScopedTypes.getModuleName();
      return new TVarReference(moduleName.simpleName(), new RefDeclaration.Module(moduleName), moduleScopedTypes.getThisType(), range);
    }
    return new TThisExpr(moduleScopedTypes.getThisType(), range);
  }

  private TypedExpression resolveFunctionCall(FunctionCall funcCall) {
    var name = funcCall.name();
    var args = funcCall.arguments();
    var range = funcCall.range();

    return switch (funcCall) {
      case LocalFunctionCall localFuncCall ->
          switch (moduleScopedTypes.getFunctionCallType(localFuncCall)) {
            case FuncCallType.Module _ -> resolveMemberFunctionCall(thisExpr(range), localFuncCall);
            case FuncCallType.LocalVar(var localVar) -> {
              var tLocalVar = getLocalVar(localVar).orElseThrow();
              var funcType = Types.asFunctionType(tLocalVar.variableType()).orElseThrow();
              var resolvedFuncType = convertUniversals(funcType, funcCall);
              var typedExprs = checkFuncArgs(name, args, resolvedFuncType.parameters(), range);
              yield new TBasicFunctionCall(TCallTarget.localVar(tLocalVar),
                  localFuncCall.functionId().name(),
                  funcType,
                  typedExprs,
                  typeUnifier.resolve(resolvedFuncType.returnType()),
                  range);
            }
          };
      case MemberFunctionCall structFuncCall -> {
        var structExpr = structFuncCall.structExpression();
        var typedExpr = infer(structExpr);
        yield resolveMemberFunctionCall(typedExpr, structFuncCall);
      }
      case ForeignFunctionCall foreignFuncCall -> resolveForeignFunctionCall(foreignFuncCall);
    };
  }


  private TypedExpression resolveForeignFieldAccess(ForeignFieldAccess fieldAccess) {
    return switch (fieldAccess) {
      case ForeignFieldAccess.Static s -> {
        var field = nameResolutionResult.getForeignField(s);
        var classType = new ClassType(field.getDeclaringClass());
        yield new TForeignFieldAccess.Static(
            s.classAlias(), s.id(), classType,
            builtinOrClassType(field.getType(), List.of()));
      }
      case ForeignFieldAccess.Instance i -> {
        var typedExpr = infer(i.expr());
        var exprType = typedExpr.type();
        if (!(exprType instanceof ClassType classType)) {
          yield addError(fieldAccess, new TypeMismatchError(
              "Cannot access foreign field on non-foreign type '%s'".formatted(exprType.toPrettyString()),
              fieldAccess.range()));
        }
        try {
          var field = classType.typeClass().getField(i.fieldName());
          yield new TForeignFieldAccess.Instance(
              typedExpr, i.id(), classType,
              builtinOrClassType(field.getType(), List.of()));
        } catch (NoSuchFieldException e) {
          yield addError(fieldAccess, new TypeMismatchError(
              "Foreign type '%s' does not contain field '%s'".formatted(
                  classType.toPrettyString(), i.fieldName()),
              fieldAccess.range()));
        }
      }
    };
  }

  private boolean argsMatchParamTypes(List<Type> params, List<Type> args, boolean isVarArgs) {
    var numParams = params.size();
    var numArgs = args.size();
    // If it's varargs, it doesn't matter if they're not equal
    if (!isVarArgs && numArgs != numParams) {
      return false;
    } else if (isVarArgs && numArgs < numParams - 1) {
      return false;
    }

    for (int i = 0; i < numArgs; i++) {
      Type paramType;
      if (isVarArgs && i >= params.size() - 1) {
        var arrType = (ArrayType) params.getLast();
        paramType = arrType.elementType();
      } else {
        paramType = params.get(i);
      }

      if (!Types.isAssignable(paramType, args.get(i))) {
        return false;
      }
    }
    return true;
  }

  private Type javaTypeToType(java.lang.reflect.Type type,
      Map<String, TypeVariable> typeVariables) {
    return switch (type) {
      case Class<?> clazz -> {
        var typeArgs = Arrays.stream(clazz.getTypeParameters())
            .map(t -> javaTypeToType(t, typeVariables))
            .toList();
        yield builtinOrClassType(clazz, typeArgs);
      }
      case java.lang.reflect.TypeVariable<?> typeVariable ->
          requireNonNull(typeVariables.get(typeVariable.getName()));
      case java.lang.reflect.ParameterizedType paramType -> {
        var typeArgs = Arrays.stream(paramType.getActualTypeArguments())
            .map(t -> javaTypeToType(t, typeVariables))
            .toList();
        yield new ClassType((Class<?>) paramType.getRawType(), typeArgs);
      }
      case WildcardType wildcard -> javaTypeToType(wildcard.getUpperBounds()[0], typeVariables);
      case GenericArrayType array -> new ArrayType(javaTypeToType(array.getGenericComponentType(), typeVariables));
      default -> throw new IllegalStateException(type.toString());
    };
  }

  private List<? extends java.lang.reflect.TypeVariable<? extends GenericDeclaration>> javaTypeParams(
      java.lang.reflect.Type type) {
    return switch (type) {
      case Class<?> clazz -> Arrays.stream(clazz.getTypeParameters()).toList();
      case java.lang.reflect.ParameterizedType paramType -> Arrays.stream(paramType.getActualTypeArguments())
          .flatMap(t -> t instanceof java.lang.reflect.TypeVariable<?> typeVar ? Stream.of(typeVar)
              : Stream.empty())
          .toList();
      default -> List.of();
    };
  }

  private Map<String, TypeVariable> executableTypeParams(
      Executable executable,
      ForeignFunctionCall funcCall
  ) {
    var receiverType = Optional.ofNullable(executable.getAnnotatedReceiverType())
        .map(AnnotatedType::getType);
    var typeParams = executable.getTypeParameters();
    if (typeParams.length == 0 && executable instanceof Constructor<?> constr) {
      typeParams = constr.getDeclaringClass().getTypeParameters();
    }
    var receiverTypeParams = receiverType.stream().flatMap(t -> javaTypeParams(t).stream());
    return Stream.concat(Arrays.stream(typeParams), receiverTypeParams)
        .collect(toMap(java.lang.reflect.TypeVariable::getName,
            t -> new TypeVariable(t.getName(), funcCall)));
  }

  private List<Type> executableParamTypes(Executable executable,
      Map<String, TypeVariable> typeParams) {
    var receiverType = Stream.ofNullable(executable.getAnnotatedReceiverType())
        .map(AnnotatedType::getType);
    return Stream.concat(receiverType, Arrays.stream(executable.getGenericParameterTypes()))
        .map(type -> javaTypeToType(type, typeParams))
        .toList();
  }

  /**
   * Compute an arg type for foreign function overload selection. For closure literals, returns
   * a lightweight {@link FunctionType} based on arity using ephemeral type variables — avoids
   * full inference which would create tracked type variables for unannotated params that get
   * re-created during the real {@code check()} pass.
   */
  private Type inferForeignArgType(Expression expr) {
    if (expr instanceof Function func) {
      var params = func.parameters().stream().map(param -> {
        var paramType = param.typeNode() != null
            ? namedTypeResolver.resolveNames(param.typeNode(), Map.of())
            : typeVarFactory.createEphemeral(param.name().toString());
        return new FunctionType.Param(paramType);
      }).toList();
      var returnTypeNode = func.functionSignature().returnTypeNode();
      var returnType = returnTypeNode != null
          ? namedTypeResolver.resolveNames(returnTypeNode, Map.of())
          : typeVarFactory.createEphemeral("return");
      return new FunctionType(params, List.of(), returnType);
    }
    return infer(expr).type();
  }

  private TypedExpression resolveForeignFunctionCall(ForeignFunctionCall funcCall) {
    var funcCandidates = nameResolutionResult.getForeignFunction(funcCall);
    // Compute arg types for overload selection. For closure literals, use a lightweight
    // FunctionType based on arity without full inference — full type-checking happens later
    // in checkForeignFuncArgTypes via check(). This avoids creating tracked TypeVariables
    // for unannotated closure params that would be flagged as unresolved.
    var argTypes = funcCall.arguments()
        .stream()
        .map(Argument::expression)
        .map(this::inferForeignArgType)
        .collect(toList());
    var classType = new ClassType(funcCandidates.ownerClass());

    for (var foreignFuncHandle : funcCandidates.functions()) {
      var executable = foreignFuncHandle.executable();
      var typeParams = executableTypeParams(executable, funcCall);
      var paramTypes = executableParamTypes(executable, typeParams);
      var isVarArgs = executable.isVarArgs();
      if (argsMatchParamTypes(paramTypes, argTypes, isVarArgs)) {
        typeVarFactory.trackAll(typeParams.values());
        // Need to alter the parameter types to omit or repeat the vararg parm type. Then in code
        // generations the extra args need to be collected into an array before passing to the func
        // (I think? Maybe it'll just work)
        var returnType = javaTypeToType(executable.getAnnotatedReturnType().getType(), typeParams);
        var checkParamTypes = isVarArgs ? argTypes : paramTypes;
        var typedExprs = checkForeignFuncArgTypes(funcCall.name(),
            funcCall.arguments(),
            checkParamTypes,
            funcCall.range());
        var resolvedReturnType = typeUnifier.resolve(returnType);
        var castType = returnType instanceof TypeVariable ? resolvedReturnType : null;

        var foreignFuncType = new ForeignFunctionType(
            foreignFuncHandle.methodHandleDesc(),
            castType);

        Varargs varargs = Varargs.none();
        if (isVarArgs) {
          var varargsIdx = paramTypes.size() - 1;
          var varargsType = (ArrayType) paramTypes.get(varargsIdx);
          varargs = Varargs.some(varargsType, varargsIdx);
        }
        return new TForeignFunctionCall(
            funcCall.classAlias(),
            funcCall.functionId().name(),
            foreignFuncType,
            typedExprs,
            varargs,
            resolvedReturnType,
            funcCall.range());
      }
    }

    var methodSignature = funcCall.name() + argTypes.stream()
        .map(Type::toPrettyString)
        .collect(joining("," + " ", "(", ")"));
    return addError(funcCall,
        new TypeLookupError("No method '%s' found on class '%s'".formatted(methodSignature,
            classType.toPrettyString()), funcCall.range()));
  }

  private void addError(RangedError error) {
    errors.add(error);
  }

  private TypedExpression addError(Expression expr, RangedError error) {
    addError(error);
    return new TypedExprWrapper(expr, new UnknownType());
  }

  /**
   * Return the boxed {@link ClassDesc} for a primitive, or the input unchanged for reference types.
   * Needed because the instantiated method type in {@link java.lang.invoke.LambdaMetafactory}
   * must use boxed types (generics erase to Object, not primitives).
   */
  private static ClassDesc boxedClassDesc(ClassDesc desc) {
    var d = desc.descriptorString();

    return switch (d) {
      case "I" -> ConstantDescs.CD_Integer;
      case "J" -> ConstantDescs.CD_Long;
      case "D" -> ConstantDescs.CD_Double;
      case "F" -> ConstantDescs.CD_Float;
      case "Z" -> ConstantDescs.CD_Boolean;
      case "B" -> ConstantDescs.CD_Byte;
      case "S" -> ConstantDescs.CD_Short;
      case "C" -> ConstantDescs.CD_Character;
      // Don't box void — LambdaMetafactory expects void → void
      default -> desc;
    };
  }

  private void memoizeExpr(Expression expr, TypedExpression typedExpr) {
    var type = typedExpr.type();
    if (type instanceof NamedType) {
      throw new IllegalArgumentException("Cannot save named type '%s' for expr: %s".formatted(type,
          expr));
    }
    typedExprs.put(expr, typedExpr);
  }

  private void putLocalVarType(LocalVariable localVar, TLocalVariable typedLocalVar) {
    var type = typedLocalVar.variableType();
    if (type instanceof NamedType) {
      throw new IllegalArgumentException("Cannot save named type '%s' for local variable: %s".formatted(type,
          localVar));
    }
    localVariables.put(localVar.id(), typedLocalVar);
  }

  private Optional<TLocalVariable> getLocalVar(LocalVariable localVar) {
    return Optional.ofNullable(localVariables.get(localVar.id()));
  }

  static final class TypeUnificationError extends AbstractRangedError {
    private final Type expectedType;
    private final Type actualType;
    @Nullable
    private final Type resolvedTypeVarType;

    public TypeUnificationError(
        Type expectedType,
        Type actualType,
        @Nullable Type resolvedTypeVarType,
        Range range,
        @Nullable Throwable cause
    ) {
      super(range, cause);
      this.expectedType = expectedType;
      this.actualType = actualType;
      this.resolvedTypeVarType = resolvedTypeVarType;
    }

    @Override
    public Phase phase() { return Phase.TYPE; }

    @Override
    public String getMessage() {
      if (resolvedTypeVarType != null) {
        return "Type '%s' should be '%s', but found '%s'".formatted(
            expectedType.toPrettyString(),
            resolvedTypeVarType.toPrettyString(),
            actualType.toPrettyString());
      }
      return "Type should be '%s', but found '%s'".formatted(expectedType.toPrettyString(),
          actualType.toPrettyString());
    }
  }

  static final class TypeMismatchError extends AbstractRangedError {
    TypeMismatchError(String message, Range range, @Nullable Throwable cause) {
      super(message, range, cause);
    }

    TypeMismatchError(String message, Range range) {
      this(message, range, null);
    }

    @Override
    public Phase phase() { return Phase.TYPE; }
  }

  record TypeLookupError(String message, Range range) implements RangedError {
    @Override
    public Phase phase() { return Phase.TYPE; }

    @Override
    public String toPrettyString(Source source) {
      return """
          %s
          %s
          """.formatted(message, source.highlight(range));
    }
  }

  record MatchNotExhaustive(String message, Range range) implements RangedError {
    @Override
    public Phase phase() { return Phase.TYPE; }

    @Override
    public String toPrettyString(Source source) {
      return """
          %s
          %s
          """.formatted(message, source.highlight(range));
    }
  }

  static final class UnknownType implements Type {
    private final UnknownTypeException exception;

    UnknownType() {
      this.exception = new UnknownTypeException();
    }

    @Override
    public String typeNameStr() {
      throw exception;
    }

    @Override
    public ClassDesc classDesc() {
      throw exception;
    }

    @Override
    public String internalName() {
      throw exception;
    }

    @Override
    public String toPrettyString() {
      return "unknown";
    }
  }

  static class UnknownTypeException extends RuntimeException {}

  static class TypeResolutionException extends RuntimeException {
    public TypeResolutionException(String message, @Nullable Exception cause) {
      super(message, cause);
    }
  }
}
