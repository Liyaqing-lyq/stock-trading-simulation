package edu.cufe.auction.world;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import static org.junit.jupiter.api.Assertions.*;
class StateDeltaCodecTest {
 @Test void typedReplayPreservesTextNodeTypesDigestsAndValidation() throws Exception {
  var writer = new com.fasterxml.jackson.databind.ObjectMapper();
  var before = java.util.Map.of("原文", "中文🐟\n", "金额", new java.math.BigDecimal("0.000"),
          "数量", java.util.List.of(7L, java.math.BigInteger.valueOf(10), (long) Integer.MAX_VALUE + 1,
                  java.math.BigInteger.valueOf(Long.MAX_VALUE), java.math.BigInteger.TEN.pow(22)));
  String text = writer.writeValueAsString(before);
  String first = StateDeltaCodec.encode("r",1,null,text);
  assertEquals(StateDeltaCodec.checkedTree("r",1,null,first), StateDeltaCodec.checkedStateTree("r",1,writer,null,first));
  String delta = StateDeltaCodec.encode("r",2,text,text);
  var expected = StateDeltaCodec.checkedTree("r",2,text,delta);
  var actual = StateDeltaCodec.checkedStateTree("r",2,writer,before,delta);
  assertEquals(expected,actual);
  assertEquals(expected.toString(),actual.toString());
  assertTrue(actual.at("/数量/0").isInt());
  assertTrue(actual.at("/数量/3").isLong());
  for (String bad : java.util.List.of(delta.replace("baseDigest\":\"", "baseDigest\":\"x"),
          delta.replace("resultDigest\":\"", "resultDigest\":\"x"), delta.replace("\"version\":", "\"extra\":1,\"version\":"),
          delta.replace("\"changes\":{}", "\"changes\":{\"原文\":{\"kind\":\"same\"}}"),
          delta.replace("\"position\":2", "\"position\":2,\"position\":2"))) {
   var oldError = assertThrows(IOException.class, () -> StateDeltaCodec.checkedTree("r",2,text,bad));
   var newError = assertThrows(IOException.class, () -> StateDeltaCodec.checkedStateTree("r",2,writer,before,bad));
   assertEquals(oldError.getClass(),newError.getClass());
   assertEquals(oldError.getMessage(),newError.getMessage());
  }
 }
 @Test void typedStateProducesTheSameArchiveBytesAsTheFrozenTextEncoding() throws Exception {
  var writer = new com.fasterxml.jackson.databind.ObjectMapper();
  var previous = new java.util.LinkedHashMap<String,Object>();
  previous.put("现金", new java.math.BigDecimal("12345678901234567890.123400"));
  previous.put("原文", "汉字🐟、引号\"与换行\n");
  previous.put("位置", 1L);
  previous.put("回执", java.util.List.of(2L, "💡", new java.math.BigDecimal("0.000")));
  var current = new java.util.LinkedHashMap<>(previous);
  current.put("现金", new java.math.BigDecimal("12345678901234567890.12340"));
  current.put("位置", Long.MAX_VALUE);
  current.put("回执", java.util.List.of(2L, "💡", new java.math.BigDecimal("1E-7"), "一条新回执"));
  String before = writer.writeValueAsString(previous), after = writer.writeValueAsString(current);
  assertEquals(StateDeltaCodec.encode("case",1,null,before), StateDeltaCodec.encodeState("case",1,writer,null,previous));
  assertEquals(StateDeltaCodec.encode("case",2,before,after), StateDeltaCodec.encodeState("case",2,writer,previous,current));
 }
 @Test void exactDecimalAndStringsAndArrayEdits() throws Exception {
  String before="{\"cash\":12345678901234567890.123400,\"input\":\"中文\\n原文\",\"a\":[1,2,3]}";
  String after="{\"cash\":12345678901234567890.123401,\"input\":\"中文\\n原文\",\"a\":[1,4],\"new\":0.00}";
  String first=StateDeltaCodec.encode("r",1,null,before);
  String restored=StateDeltaCodec.apply("r",1,null,first);
  assertTrue(restored.contains("12345678901234567890.123400"));
  String delta=StateDeltaCodec.encode("r",2,restored,after);
  String result=StateDeltaCodec.apply("r",2,restored,delta);
  assertTrue(result.contains("12345678901234567890.123401")); assertTrue(result.contains("0.00"));
  String scaleOnly=after.replace("0.00}","0.000}");
  assertTrue(StateDeltaCodec.apply("r",3,result,StateDeltaCodec.encode("r",3,result,scaleOnly)).contains("0.000"));
  assertThrows(IOException.class,()->StateDeltaCodec.apply("other",2,restored,delta));
  assertThrows(IOException.class,()->StateDeltaCodec.apply("r",3,restored,delta));
  assertThrows(IOException.class,()->StateDeltaCodec.apply("r",2,result,delta));
  assertThrows(IOException.class,()->StateDeltaCodec.apply("r",2,restored,delta.replace("123401","123402")));
 }
 @Test void compactOperatingVersionIsExplicitAndLegacyFactoryRejectsIt(@TempDir Path dir) throws Exception {
  Path file=dir.resolve("world.journal");
  try(var world=ComposedIndustryScenario.openCompactOperatingAutonomous(file)) {assertEquals("v1",world.profile().manifest().dataVersions().get("external-demand"));world.advanceTo(10);}
  try(var world=ComposedIndustryScenario.openCompactOperatingAutonomous(file)) {assertEquals(10,world.snapshot().timeMillis());}
  assertThrows(IOException.class,()->ComposedIndustryScenario.openOperatingAutonomous(file));
 }
 @Test void compactRuntimeReopensAndHistoryAndAppend(@TempDir Path dir) throws Exception {
  Path file=dir.resolve("world.journal"); WorldRuntime.Snapshot saved;
  try(var world=ComposedIndustryScenario.openCompactAccountableAutonomous(file)) {
   assertEquals("delta-v1",world.profile().manifest().dataVersions().get("state-storage"));
   var initial=world.snapshot();world.advanceTo(10);saved=world.snapshot();assertEquals(initial,world.historyFrame(initial.position()).snapshot());assertEquals(saved,world.historyFrame(saved.position()).snapshot());
   assertFalse(world.branchSupport(saved.position()).supported());
  }
  try(var world=ComposedIndustryScenario.openCompactAccountableAutonomous(file)) { assertEquals(saved,world.snapshot());world.advanceTo(11);assertEquals(11,world.snapshot().timeMillis()); }
 }
}
