package com.pentlander.sasquach.backend;

import static com.pentlander.sasquach.backend.ClassGenerator.CD_STRUCT_BASE;
import static com.pentlander.sasquach.backend.ClassGenerator.INSTANCE_FIELD;
import static com.pentlander.sasquach.backend.GeneratorUtil.tryBox;
import static com.pentlander.sasquach.type.Types.asStructType;
import static com.pentlander.sasquach.type.Types.classDesc;

import com.pentlander.sasquach.ast.expression.Value;
import com.pentlander.sasquach.backend.AnonFunctions.NamedAnonFunc;
import com.pentlander.sasquach.backend.BytecodeGenerator.CodeGenerationException;
import com.pentlander.sasquach.backend.TLocalVarMeta.TVarMeta;
import com.pentlander.sasquach.name.QualifiedModuleName;
import com.pentlander.sasquach.name.UnqualifiedName;
import com.pentlander.sasquach.runtime.bootstrap.Func;
import com.pentlander.sasquach.runtime.bootstrap.FuncBootstrap;
import com.pentlander.sasquach.runtime.bootstrap.SamBootstrap;
import com.pentlander.sasquach.runtime.bootstrap.StructDispatch;
import com.pentlander.sasquach.runtime.bootstrap.SwitchBootstraps;
import com.pentlander.sasquach.tast.TFunctionParameter;
import com.pentlander.sasquach.tast.TPattern;
import com.pentlander.sasquach.tast.TypedNode;
import com.pentlander.sasquach.tast.expression.*;
import com.pentlander.sasquach.tast.expression.TBasicFunctionCall.TArgs;
import com.pentlander.sasquach.tast.expression.TBasicFunctionCall.TCallTarget.LocalVar;
import com.pentlander.sasquach.tast.expression.TBasicFunctionCall.TCallTarget.Struct;
import com.pentlander.sasquach.tast.expression.TBinaryExpression.TBooleanExpression;
import com.pentlander.sasquach.tast.expression.TForeignFunctionCall.Varargs;
import com.pentlander.sasquach.tast.expression.TStruct.TField;
import com.pentlander.sasquach.tast.expression.TVarReference.RefDeclaration.Local;
import com.pentlander.sasquach.tast.expression.TVarReference.RefDeclaration.Module;
import com.pentlander.sasquach.tast.expression.TVarReference.RefDeclaration.Singleton;
import com.pentlander.sasquach.type.BuiltinType;
import com.pentlander.sasquach.type.FunctionType;
import com.pentlander.sasquach.type.StructType;
import com.pentlander.sasquach.type.Type;
import com.pentlander.sasquach.type.Types;
import com.pentlander.sasquach.type.TypeVariable;
import com.pentlander.sasquach.type.UniversalType;
import java.io.PrintStream;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.LocalVariable;
import java.lang.classfile.instruction.OperatorInstruction;
import java.lang.classfile.instruction.SwitchCase;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicCallSiteDesc;
import java.lang.constant.MethodHandleDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;
import jdk.dynalink.Namespace;
import jdk.dynalink.StandardNamespace;
import jdk.dynalink.StandardOperation;
import org.jspecify.annotations.Nullable;

@SuppressWarnings("preview")
final class ExpressionGenerator {
  private final Map<String, byte[]> generatedClasses = new HashMap<>();
  private final Deque<Label> loopLabels = new ArrayDeque<>();
  private final AnonFunctions anonFunctions;
  private final QualifiedModuleName parentModuleName;
  private final CodeBuilder cob;
  private final ExprContext context;
  private final TLocalVarMeta localVarMeta;
  @Nullable private TypedNode contextNode;

  ExpressionGenerator(
      QualifiedModuleName parentModuleName, CodeBuilder cob, ExprContext context, String functionName,
      List<TFunctionParameter> params) {
    this.parentModuleName = parentModuleName;
    this.cob = cob;
    this.context = context;
    this.anonFunctions = new AnonFunctions(functionName);
    this.localVarMeta = TLocalVarMeta.of(params, context);
  }

  private void addContextNode(TypedNode node) {
    contextNode = node;
  }

  /** Push an integer constant using the appropriate JVM instruction based on value range. */
  private static void pushInt(CodeBuilder cob, int value) {
    if (value >= Byte.MIN_VALUE && value <= Byte.MAX_VALUE) {
      cob.bipush(value);
    } else if (value >= Short.MIN_VALUE && value <= Short.MAX_VALUE) {
      cob.sipush(value);
    } else {
      cob.ldc(value);
    }
  }

  public ExpressionGenerator initParams() {
    localVarMeta.varMeta().forEach(this::attachVarMeta);
    return this;
  }

  public Map<String, byte[]> getGeneratedClasses() {
    return Map.copyOf(generatedClasses);
  }

  public List<NamedAnonFunc> namedAnonFuncs() {
    return anonFunctions.getFunctions();
  }

  public void generateExpr(TypedExpression expression) {
    try {
      generate(expression);
    } catch (RuntimeException e) {
      throw new CodeGenerationException(contextNode, e);
    }
  }

  Type type(TypedNode expression) {
    return type(expression.type());
  }

  StructType type(TStruct expression) {
    return (StructType) type(expression.structType());
  }

  Type type(Type type) {
    if (type instanceof TypeVariable typeVar) {
      return typeVar.resolvedType().orElseThrow();
    }
    return type;
  }

  void attachVarMeta(TVarMeta varMeta) {
    var localVar = varMeta.localVar();
    cob.with(LocalVariable.of(
        varMeta.idx(),
        localVar.name().toString(),
        localVar.variableType().classDesc(),
        cob.newBoundLabel(),
        cob.endLabel()));
  }

  void generate(TypedExpression expression) {
    addContextNode(expression);
    cob.lineNumber(expression.range().start().line());

    switch (expression) {
      case TNot not -> {
        generate(not.expr());
        cob.ifThenElse(CodeBuilder::iconst_0, CodeBuilder::iconst_1);
      }
      case TNegate negate -> {
        generate(negate.expr());
        // Emit ineg/lneg/fneg/dneg bytecode
        var opcode = switch (TypeKind.from(negate.type().classDesc())) {
          case INT -> Opcode.INEG;
          case LONG -> Opcode.LNEG;
          case FLOAT -> Opcode.FNEG;
          case DOUBLE -> Opcode.DNEG;
          default -> throw new IllegalStateException("Cannot negate type: " + negate.type());
        };
        cob.with(OperatorInstruction.of(opcode));
      }
      case TPrintStatement printStatement -> {
        var printStreamDesc = classDesc(PrintStream.class);
        cob.getstatic(classDesc(System.class), "out", printStreamDesc);
        var expr = printStatement.expression();
        generate(expr);
        var typeKind = TypeKind.from(type(expr).classDesc());
        var classDesc = switch (typeKind) {
          case REFERENCE -> ConstantDescs.CD_Object;
          default -> typeKind.upperBound();
        };
        var methodType = MethodTypeDesc.of(ConstantDescs.CD_void, classDesc);
        cob.invokevirtual(printStreamDesc, "println", methodType);
      }
      case TVariableDeclaration varDecl -> {
        var varDeclExpr = varDecl.expression();
        var varMeta = localVarMeta.push(varDecl);
        attachVarMeta(varMeta);
        generate(varDeclExpr);
        generateStoreVar(cob, type(varDeclExpr), varMeta.idx());
      }
      case TVarReference varReference -> {
        switch (varReference.refDeclaration()) {
          case Local(var localVar) ->
              // Getting an NPE here. Need to update function signature to include the parameters
            // for the captured vars
              generateLoadVar(localVar);
          case Module(var moduleId) ->
              cob.getstatic(moduleId.toClassDesc(), INSTANCE_FIELD, type(varReference).classDesc());
          case Singleton(var singletonType) -> cob.getstatic(singletonType.internalClassDesc(),
              INSTANCE_FIELD,
              type(varReference).classDesc());
        }
      }
      case Value value -> {
        var type = type(value);
        var literal = value.value();
        if (type instanceof BuiltinType builtinType) {
          switch (builtinType) {
            case BOOLEAN -> {
              boolean boolValue = Boolean.parseBoolean(literal);
              cob.bipush(boolValue? 1 : 0);
            }
            case INT, BYTE, SHORT -> {
              int intValue = Integer.parseInt(literal);
              pushInt(cob, intValue);
            }
            case LONG -> {
              long longValue = Long.parseLong(literal);
              cob.ldc(longValue);
            }
            case FLOAT -> {
              float floatValue = Float.parseFloat(literal);
              cob.ldc(floatValue);
            }
            case DOUBLE -> {
              double doubleValue = Double.parseDouble(literal);
              cob.ldc(doubleValue);
            }
            case CHAR -> pushInt(cob, literal.charAt(0));
            case STRING -> cob.ldc(literal.replace("\"", ""));
            case VOID -> cob.aconst_null();
          }
        }
      }
      case TArrayValue arrayValue -> {
        // TODO: Support primitive arrays.
        pushInt(cob, arrayValue.expressions().size());
        cob.anewarray(arrayValue.type().classDesc().componentType());

        var expressions = arrayValue.expressions();
        for (int i = 0; i < expressions.size(); i++) {
          var expr = expressions.get(i);
          cob.dup().ldc(i);
          generate(expr);
          cob.aastore();
        }
      }
      case TBinaryExpression binExpr -> {
        switch (binExpr) {
          case TBinaryExpression.TMathExpression mathExpr -> {
            generate(binExpr.left());
            generate(binExpr.right());
            var opcode = switch (mathExpr.operator()) {
              case PLUS -> Opcode.IADD;
              case MINUS -> Opcode.ISUB;
              case TIMES -> Opcode.IMUL;
              case DIVIDE -> Opcode.IDIV;
            };
            cob.with(OperatorInstruction.of(opcode));
          }
          case TBinaryExpression.TCompareExpression cmpExpr -> {
            generate(binExpr.left());
            generate(binExpr.right());
            var opCode = switch (cmpExpr.operator()) {
              case EQ -> Opcode.IF_ICMPEQ;
              case NE -> Opcode.IF_ICMPNE;
              case GE -> Opcode.IF_ICMPGE;
              case LE -> Opcode.IF_ICMPLE;
              case LT -> Opcode.IF_ICMPLT;
              case GT -> Opcode.IF_ICMPGT;
            };
            cob.ifThenElse(opCode, CodeBuilder::iconst_1, CodeBuilder::iconst_0);
          }
          case TBooleanExpression boolExpr -> {
            Consumer<Label> opCode = switch (boolExpr.operator()) {
              case AND -> cob::ifeq;
              case OR -> cob::ifne;
            };
            generate(binExpr.left());
            cob.dup();
            var labelEnd = cob.newLabel();
            opCode.accept(labelEnd);
            cob.pop();
            generate(binExpr.right());
            cob.labelBinding(labelEnd);
          }
        }
      }
      case TIfExpression ifExpr -> {
        generate(ifExpr.condition());
        var falseLabel = cob.newLabel();
        var endLabel = cob.newLabel();
        var hasFalseExpr = ifExpr.falseExpression() != null;
        var ifEqLabel = hasFalseExpr ? falseLabel : endLabel;
        cob.ifeq(ifEqLabel);
        generate(ifExpr.trueExpression());
        if (hasFalseExpr) {
          cob.goto_(endLabel)
              .labelBinding(falseLabel);
          generate(ifExpr.falseExpression());
        } else {
          generatePop(ifExpr.trueExpression());
        }
        cob.labelBinding(endLabel);
      }
      case TStruct struct -> {
        if (struct instanceof TLiteralStruct) {
          var classGen = new ClassGenerator(parentModuleName);
          generatedClasses.putAll(classGen.generate(struct));
        }

        generateStructInit(struct);
      }
      case TFieldAccess fieldAccess -> {
        generate(fieldAccess.expr());
        var structType = asStructType(fieldAccess.expr().type()).orElseThrow();
        generateFieldAccess(cob, fieldAccess.fieldName(), structType.fieldType(fieldAccess.fieldName()));
      }
      case TBlock block -> generateBlock(block);
      case TForeignFieldAccess foreignFieldAccess -> {
        switch (foreignFieldAccess) {
          case TForeignFieldAccess.Static s -> cob.fieldAccess(
              Opcode.GETSTATIC, s.ownerType().classDesc(),
              s.id().name().toString(), s.fieldType().classDesc());
          case TForeignFieldAccess.Instance i -> {
            generate(i.expr());
            cob.fieldAccess(Opcode.GETFIELD, i.ownerType().classDesc(),
                i.id().name().toString(), i.fieldType().classDesc());
          }
        }
      }
      case TFunctionCall functionCall -> generateFunctionCall(functionCall);
      case TLoop loop -> {
        loop.varDeclarations().forEach(this::generate);
        var recurPoint = cob.newBoundLabel();
        loopLabels.addLast(recurPoint);
        generate(loop.expression());
        loopLabels.removeLast();
      }
      case TRecur recur -> {
        // Evaluate all args into temporaries first to avoid overwriting loop vars
        // that are referenced by later args (e.g. recur(i + 1, sum + i))
        var tempIdxs = new int[recur.arguments().size()];
        for (int i = 0; i < recur.arguments().size(); i++) {
          var arg = recur.arguments().get(i);
          generate(arg);
          int tempIdx = localVarMeta.pushHidden();
          generateStoreVar(cob, type(arg), tempIdx);
          tempIdxs[i] = tempIdx;
        }
        // Now store from temporaries into the actual loop variables
        for (int i = 0; i < recur.arguments().size(); i++) {
          var arg = recur.arguments().get(i);
          var varDecl = recur.localVars().get(i);
          GeneratorUtil.generateLoadVar(cob, type(arg), tempIdxs[i]);
          generateStoreVar(cob, type(arg), localVarMeta.get(varDecl).idx());
        }
        cob.goto_(loopLabels.getLast());
      }
      case TFunction func -> {
        var funcTypeDesc = func.typeWithCaptures().functionTypeDesc();
        var anonFuncName = anonFunctions.add(func);
        var captures = func.captures();

        pushInt(cob, captures.size());
        cob.anewarray(ConstantDescs.CD_Object);
        for (int i = 0; i < captures.size(); i++) {
          var capture = captures.get(i);
          cob.dup();
          pushInt(cob, i);
          generateLoadVar(capture);
          GeneratorUtil.box(cob, capture.variableType());
          cob.aastore();
        }
        cob.invokedynamic(FuncBootstrap.bootstrapFuncInit(anonFuncName, funcTypeDesc));
      }
      case TSamConversion sam -> {
        generate(sam.function());  // pushes Func onto stack
        // invokedynamic: (Func) -> samInterface
        cob.invokedynamic(SamBootstrap.bootstrapDesc(
            sam.samMethodName(), sam.samInterface(),
            sam.erasedSamMethodType(), sam.instantiatedSamMethodType()));
      }
      case TApplyOperator applyOperator -> generate(applyOperator.functionCall());
      case TMatch match -> {
        generate(match.expr());
        cob.dup();
        int exprVarIdx = localVarMeta.pushHidden();
        generateStoreVar(cob, type(match.expr()), exprVarIdx);

        cob.iconst_0();

        var branches = match.branches();
        var branchTypes = branches.stream()
            .map(branch -> branch.pattern().type())
            .map(GeneratorUtil::internalClassDesc)
            .toArray(ConstantDesc[]::new);
        var callSiteDesc = SwitchBootstraps.DCSD_SWITCH.withArgs(branchTypes);
        cob.invokedynamic(callSiteDesc);

        var switchCases = new ArrayList<SwitchCase>(branches.size());
        for (int i = 0; i < branches.size(); i++) {
          switchCases.add(SwitchCase.of(i, cob.newLabel()));
        }
        var defaultLabel = cob.newLabel();
        cob.tableswitch(0, branches.size() - 1, defaultLabel, switchCases)
            .labelBinding(defaultLabel);

        var exDesc = classDesc(MatchException.class);
        generateNewDup(exDesc);
        cob.aconst_null()
            .aconst_null();

        var methodDesc = MethodHandleDesc.ofConstructor(exDesc,
            ConstantDescs.CD_String,
            ConstantDescs.CD_Throwable);
        generate(methodDesc);
        cob.athrow();

        var endLabel = cob.newLabel();
        for (int i = 0; i < branches.size(); i++) {
          cob.labelBinding(switchCases.get(i).target());
          var branch = branches.get(i);
          switch (branch.pattern()) {
            // No-op, don't need to load any vars
            case TPattern.TSingleton _ -> {}
            case TPattern.TVariantTuple variantTuple -> {
              var variantType = variantTuple.type();
              var tupleFieldTypes = List.copyOf(variantType.memberTypes().entrySet());
              var bindings = variantTuple.bindings();
              // Need to look up the types of the bindings, allocate a variable for each field,
              // then store the value of the field in the variable
              for (int j = 0; j < bindings.size(); j++) {
                // Load the value of the field and cast it
                GeneratorUtil.generateLoadVar(cob, variantType, exprVarIdx);
                cob.checkcast(variantType.internalClassDesc());

                var field = tupleFieldTypes.get(j);
                generateFieldAccess(cob, field.getKey(), field.getValue());

                // Store the value in the pattern variable
                var binding = bindings.get(j);
                var bindType = type(binding);
                int idx = localVarMeta.push(binding).idx();
                generateStoreVar(cob, bindType, idx);
              }
            }
            case TPattern.TVariantStruct variantStruct -> {
              var variantType = variantStruct.type();
              for (var binding : variantStruct.bindings()) {
                GeneratorUtil.generateLoadVar(cob, variantType, exprVarIdx);
                cob.checkcast(variantType.internalClassDesc());

                var fieldType = variantType.fieldType(binding.name());
                generateFieldAccess(cob, binding.name(), fieldType);

                var bindType = type(binding);
                int idx = localVarMeta.push(binding).idx();
                generateStoreVar(cob, bindType, idx);
              }

            }
          }
          generate(branches.get(i).expr());
          cob.goto_(endLabel);
        }
        cob.labelBinding(endLabel);
      }
      case TStringTemplate strTmpl -> {
        // Build the recipe string for StringConcatFactory.
        // Literal parts are inlined as constants, interpolated values use \1 placeholder.
        var parts = strTmpl.parts();
        var exprs = strTmpl.expressions();
        var recipe = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
          recipe.append(parts.get(i));
          if (i < exprs.size()) {
            recipe.append('\1');
          }
        }

        // Push each interpolated expression onto the stack
        for (var expr : exprs) {
          generate(expr);
        }

        // Build the method type: (String, String, ...) -> String
        var paramDescs = exprs.stream()
            .map(e -> type(e).classDesc())
            .toArray(ClassDesc[]::new);
        var concatMethodType = MethodTypeDesc.of(ConstantDescs.CD_String, paramDescs);

        // invokedynamic to StringConcatFactory.makeConcatWithConstants
        cob.invokedynamic(DynamicCallSiteDesc.of(
            MethodHandleDesc.ofMethod(
                DirectMethodHandleDesc.Kind.STATIC,
                ClassDesc.of("java.lang.invoke.StringConcatFactory"),
                "makeConcatWithConstants",
                MethodTypeDesc.of(
                    ClassDesc.of("java.lang.invoke.CallSite"),
                    ClassDesc.of("java.lang.invoke.MethodHandles$Lookup"),
                    ConstantDescs.CD_String,
                    ClassDesc.of("java.lang.invoke.MethodType"),
                    ConstantDescs.CD_String,
                    ClassDesc.ofDescriptor("[Ljava/lang/Object;"))),
            "makeConcatWithConstants",
            concatMethodType,
            recipe.toString()));
      }
      case TypedExprWrapper _ -> throw new IllegalStateException("Unrecognized expression: " + expression);
      case TThisExpr _ -> {
        if (context.isStatic()) {
          var moduleClassDesc = parentModuleName.toClassDesc();
          cob.getstatic(moduleClassDesc, INSTANCE_FIELD, moduleClassDesc);
        } else {
          cob.aload(cob.receiverSlot());
        }
      }
    }
  }

  private void generateFunctionCall(TFunctionCall functionCall) {
    var name = functionCall.name();
    var args = functionCall.arguments();
    var returnType = functionCall.returnType();

    switch (functionCall) {
      case TForeignFunctionCall foreignFuncCall -> {
        var foreignFuncType = foreignFuncCall.foreignFunctionType();
        if (foreignFuncType.isConstructor()) {
          generateNewDup(foreignFuncType.ownerDesc());
        }

        if (foreignFuncCall.varargs() instanceof Varargs.Some(var arrayType, int varargsIdx)
            && args.size() >= varargsIdx) {
          for (int i = 0; i < varargsIdx; i++) {
            generate(args.get(i));
          }

          // Load array size
          cob.ldc(args.size() - varargsIdx);

          var elementClassDesc = arrayType.elementType().classDesc();
          var typeKind = TypeKind.from(elementClassDesc);
          if (typeKind == TypeKind.REFERENCE) {
            cob.anewarray(elementClassDesc);
          } else {
            cob.newarray(typeKind);
          }
          var arrIdx = 0;
          for (int i = varargsIdx; i < args.size(); i++) {
            cob.dup().ldc(arrIdx++);
            generate(args.get(i));
            cob.arrayStore(typeKind);
          }
        } else {
          args.forEach(this::generate);
        }

        generate(foreignFuncType.methodHandleDesc());
        var castType = foreignFuncType.castType();
        if (castType != null) {
          cob.checkcast(castType.classDesc());
        }
      }
      case TBasicFunctionCall structFuncCall -> {
        var funcType = structFuncCall.functionType();
        switch (structFuncCall.callTarget()) {
          case LocalVar(var localVar) -> {
            generateLoadVar(localVar);
            cob.aconst_null();
          }
          case Struct(var structExpr) -> {
            generate(structExpr);
            cob.dup();
            // Consume one of the struct references to create a Func object, making the stack:
            // Struct -> Func, then swap them since the func call expects the order to be Func -> Struct
            generateFieldAccess(cob, name, funcType);
            cob.swap();
          }
        }

        generateArgs(structFuncCall.typedArgs(), funcType.parameters());
        var funcTypeDesc = funcType.functionTypeDesc().insertParameterTypes(0, Func.CD, ConstantDescs.CD_Object);
        cob.invokedynamic(DynamicCallSiteDesc.of(
            StructDispatch.MHD_BOOTSTRAP_MEMBER,
            StandardOperation.CALL.toString(),
            funcTypeDesc));
        var funcCallType = type(structFuncCall);
        tryUnbox(funcCallType, returnType);
      }
    }
  }

  private static void generateFieldAccess(
      CodeBuilder cob,
      UnqualifiedName fieldName,
      Type fieldType
  ) {
    var isFunc = Types.asFunctionType(fieldType).isPresent();
    var namespaces = isFunc ? new Namespace[]{StandardNamespace.PROPERTY, StandardNamespace.METHOD}
        : new Namespace[]{StandardNamespace.PROPERTY};
    var operation = StandardOperation.GET
        .withNamespaces(namespaces)
        .named(fieldName)
        .toString();
    var typeDesc = MethodTypeDesc.of(fieldType.classDesc(), CD_STRUCT_BASE);

    cob.invokedynamic(DynamicCallSiteDesc.of(StructDispatch.MHD_BOOTSTRAP_MEMBER, operation, typeDesc));
  }

  private void generateArgs(TArgs typedArgs, List<FunctionType.Param> params) {
    var args = typedArgs.args();
    for (int i = 0; i < args.size(); i++) {
      var expr = args.get(i);
      generate(expr);
      tryBox(cob, type(expr), params.get(i).type());
    }
  }

  // TODO: Add test to ensure that the arguments are passed in in a consistent order. Field args
  //  should be evaluated in the order they appear, but that doesn't necessarily correspond with
  //  the order of the constructor parameters. Since we're iterating over a hashmap, the order is
  //  not consistent.
  void generateStructInit(TStruct struct) {
    var structType = type(struct);
    var structClassDesc = structType.internalClassDesc();
    var fields = struct.fields();

    if (struct instanceof TLiteralStruct literalStruct && !literalStruct.spreads().isEmpty()) {
      var fieldNames = new ConstantDesc[struct.fields().size()];
      for (int i = 0; i < fields.size(); i++) {
        TField tField = fields.get(i);
        fieldNames[i] = tField.name().toString();
        generateExpr(tField.expr());
      }
      literalStruct.spreads().forEach(spread -> {
        if (spread instanceof TVarReference varRef) {
          switch (varRef.refDeclaration()) {
            case Local(var localVar) -> {
              var spreadStructType = Types.asStructType(localVar.variableType()).orElseThrow();
              GeneratorUtil.generateLoadVar(cob, spreadStructType, localVarMeta.get(localVar).idx());
            }
            case Module module -> {
              // TODO
            }
            case Singleton _ -> throw new IllegalStateException("Cannot spread singleton");
          }
        } else {
          generateExpr(spread);
        }
      });

      var paramClassDescs = Stream.concat(fields.stream().map(field -> field.type().classDesc()),
          literalStruct.spreads().stream().map(spread -> spread.type().classDesc())).toList();
      var typeDesc = MethodTypeDesc.of(structType.classDesc(), paramClassDescs);
      var callSiteDesc = DynamicCallSiteDesc.of(StructDispatch.MHD_BOOTSTRAP_SPREAD, typeDesc)
          .withArgs(fieldNames);
      cob.invokedynamic(callSiteDesc);
      return;
    }
    generateNewDup(structClassDesc);

    var params = struct.constructorParams();
    var paramDescs = new ClassDesc[params.size()];
    for (int i = 0; i < fields.size(); i++) {
      var field = fields.get(i);
      var paramType = params.get(i);
      generateExpr(field.expr());
      tryBox(cob, field.type(), paramType);
      paramDescs[i] = paramType.classDesc();
    }
    generate(MethodHandleDesc.ofConstructor(structClassDesc, paramDescs));
  }

  private void generateLoadVar(TLocalVariable localVar) {
    var varMeta = localVarMeta.get(localVar);
    GeneratorUtil.generateLoadVar(cob, varMeta.localVar().variableType(), varMeta.idx());
  }

  private static void generateStoreVar(CodeBuilder cob, Type type, int idx) {
    cob.storeLocal(TypeKind.from(type.classDesc()), idx);
  }

  private void generateBlock(TBlock block) {
    var expressions = block.expressions();
    for (int i = 0; i < expressions.size(); i++) {
      var expr = expressions.get(i);
      generate(expr);
      if (i != expressions.size() - 1) {
        generatePop(expr);
      }
    }
  }

  private void generatePop(TypedExpression expr) {
    if (!(expr instanceof TVariableDeclaration) && !type(expr).equals(BuiltinType.VOID)) {
      cob.pop();
    }
  }

  /**
   * Convert a boxed type into its primitive type.
   */
  void tryUnbox(Type expectedType, Type actualType) {
    if (expectedType instanceof BuiltinType builtinType && builtinType == BuiltinType.INT
        && (actualType instanceof UniversalType)) {
      cob.checkcast(ConstantDescs.CD_Integer)
          .invokevirtual(ConstantDescs.CD_Integer,
              "intValue",
              MethodTypeDesc.of(ConstantDescs.CD_int));
    }
  }

  private void generate(DirectMethodHandleDesc methodHandleDesc) {
    GeneratorUtil.generate(cob, methodHandleDesc);
  }

  private void generateNewDup(ClassDesc classDesc) {
    cob.new_(classDesc).dup();
  }

  public enum ExprContext {
    INIT, NAMED_FUNC, ANON_FUNC;

    public boolean isStatic() {
      return this.equals(ANON_FUNC);
    }
  }
}
