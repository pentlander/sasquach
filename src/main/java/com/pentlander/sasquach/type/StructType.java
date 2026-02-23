package com.pentlander.sasquach.type;

import static java.util.Objects.requireNonNullElseGet;
import static java.util.stream.Collectors.joining;

import com.pentlander.sasquach.name.StructName;
import com.pentlander.sasquach.name.StructName.SyntheticName;
import com.pentlander.sasquach.name.UnqualifiedName;
import com.pentlander.sasquach.runtime.StructBase;
import com.pentlander.sasquach.type.StructType.RowModifier.NamedRow;
import com.pentlander.sasquach.type.StructType.RowModifier.UnnamedRow;
import java.lang.constant.ClassDesc;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.SequencedMap;
import java.util.StringJoiner;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Type of a struct.
 *
 * @param memberTypes Map of field names to types. Field types include any value type, as well as
 *                    functions.
 * @param rowModifiers List of row modifiers. Empty means no row (concrete struct).
 */
public record StructType(StructName name, List<TypeParameter> typeParameters,
                         SequencedMap<UnqualifiedName, Type> memberTypes,
                         List<RowModifier> rowModifiers) implements ParameterizedType, VariantType,
    TypeNester {
  private static final String PREFIX = "Struct";
  private static final Pattern TUPLE_FIELD_PATTERN = Pattern.compile("^_[0-9]+$");

  public StructType(
      @Nullable StructName name,
      List<TypeParameter> typeParameters,
      SequencedMap<UnqualifiedName, Type> memberTypes,
      List<RowModifier> rowModifiers
  ) {
    this.name = requireNonNullElseGet(
        name,
        () -> SyntheticName.unqualified(PREFIX + hashFieldTypes(memberTypes)));
    this.typeParameters = typeParameters;
    this.memberTypes = memberTypes;
    this.rowModifiers = rowModifiers;
  }

  public StructType(StructName name, SequencedMap<UnqualifiedName, Type> fieldTypes) {
    this(name, List.of(), fieldTypes, List.of());
  }

  public static StructType synthetic(SequencedMap<UnqualifiedName, Type> memberTypes) {
    var name = SyntheticName.unqualified(PREFIX + hashFieldTypes(memberTypes));
    return new StructType(name, memberTypes);
  }

  @Override
  public String typeNameStr() {
    return name.toString();
  }

  public boolean isTuple() {
    return memberTypes.keySet().stream().allMatch(name -> TUPLE_FIELD_PATTERN.matcher(name.toString()).matches());
  }

  public FunctionType constructorType() {
    return constructorType(this);
  }

  public FunctionType constructorType(ParameterizedType returnType) {
    var isTuple = isTuple();
    var params = memberTypes()
        .entrySet()
        .stream()
        .map(entry -> new FunctionType.Param(entry.getValue()))
        .toList();
    return new FunctionType(params, returnType.typeParameters(), returnType);
  }

  private static String hashFieldTypes(Map<UnqualifiedName, Type> fieldTypes) {
    return Integer.toHexString(fieldTypes.entrySet()
        .stream()
        .sorted(Entry.comparingByKey())
        .toList()
        .hashCode());
  }

  public @Nullable Type fieldType(UnqualifiedName fieldName) {
    return memberTypes.get(fieldName);
  }

  @Override
  public ClassDesc classDesc() {
    return isRow() || isSynthetic() ? StructBase.CD : internalClassDesc();
  }

  @Override
  public String internalName() {
    return typeNameStr().replace(".", "/");
  }

  public ClassDesc internalClassDesc() {
    return ClassDesc.ofInternalName(internalName());
  }

  private boolean isSynthetic() {
    return name instanceof SyntheticName;
  }

  @Override
  public String toPrettyString() {
    if (name instanceof SyntheticName) {
      var joiner = new StringJoiner(", ", "{ ", " }");
      var fieldTypesStr = memberTypes().entrySet()
          .stream()
          .map(e -> e.getKey() + ": " + e.getValue().toPrettyString())
          .collect(joining(", "));
      if (!fieldTypesStr.isBlank()) joiner.add(fieldTypesStr);

      for (var mod : rowModifiers) {
        var rowStr = switch (mod) {
          case NamedRow(var type) -> ".." + type.toPrettyString();
          case UnnamedRow _ -> "..";
        };
        joiner.add(rowStr);
      }

      return joiner.toString();
    }
    return name.toPrettyString();
  }

  public boolean isRow() {
    return !rowModifiers.isEmpty();
  }

  public sealed interface RowModifier {
    record NamedRow(Type type) implements RowModifier {}

    final class UnnamedRow implements RowModifier {
      private static final UnnamedRow INSTANCE = new UnnamedRow();
      private UnnamedRow() {}
    }

    static UnnamedRow unnamedRow() {
      return UnnamedRow.INSTANCE;
    }
  }
}
