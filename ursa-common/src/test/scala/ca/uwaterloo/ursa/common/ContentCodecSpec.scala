package ca.uwaterloo.ursa.common

import java.io.ByteArrayOutputStream

import org.scalatest.funsuite.AnyFunSuite

class ContentCodecSpec extends AnyFunSuite {

  private val texts = Seq("", "class A {}\n", "café 日本語 😀 line\r\n\ttab", "x" * 5000)

  test("a text round trips, including empty and non ascii text") {
    texts.foreach(text => assert(ContentCodec.decompress(ContentCodec.compress(text)) == text))
  }

  test("members glued together can be read back by their byte range") {
    val glued = new ByteArrayOutputStream()
    val ranges = texts.map { text =>
      val member = ContentCodec.compress(text)
      val offset = glued.size().toLong
      glued.write(member)
      (offset, member.length)
    }
    val all = glued.toByteArray
    texts.zip(ranges).foreach { case (text, (offset, length)) =>
      assert(ContentCodec.decompress(all.slice(offset.toInt, offset.toInt + length)) == text)
    }
  }

  test("index lines round trip and bad lines are rejected") {
    assert(ContentCodec.parseIndexLine(ContentCodec.indexLine(7L, 1234567890123L, 42)) == Some((7L, (1234567890123L, 42))))
    assert(ContentCodec.parseIndexLine("7\tx\t3").isEmpty)
    assert(ContentCodec.parseIndexLine("7").isEmpty)
  }
}
