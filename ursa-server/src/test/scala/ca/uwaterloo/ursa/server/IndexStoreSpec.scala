package ca.uwaterloo.ursa.server

import java.nio.charset.StandardCharsets
import java.nio.file.Files

import org.scalatest.funsuite.AnyFunSuite

class IndexStoreSpec extends AnyFunSuite {

  test("a stats.json that is not an object is refused by name") {
    val dir = Files.createTempDirectory("ursa-bad-stats")
    Files.write(dir.resolve("stats.json"), "[]".getBytes(StandardCharsets.UTF_8))
    val error = intercept[IllegalArgumentException](IndexStore.load(dir.toFile))
    assert(error.getMessage.endsWith("stats.json must hold a JSON object"), error.getMessage)
  }
}
