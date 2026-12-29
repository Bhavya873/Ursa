package ca.uwaterloo.ursa.server

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

import org.scalatest.funsuite.AnyFunSuite

//the files in results/ are packaged with the demo index and served by /api/results
class PublishedResultsSpec extends AnyFunSuite {

  test("no result file records a local path") {
    val files = new File("../results").listFiles().filter(_.getName.endsWith(".json"))
    assert(files.nonEmpty)
    val naming = files.filter { file =>
      val text = new String(Files.readAllBytes(file.toPath), StandardCharsets.UTF_8)
      text.contains("\"indexDir\"") || text.contains("\"inputPath\"")
    }
    assert(naming.map(_.getName).toSeq == Seq())
  }
}
