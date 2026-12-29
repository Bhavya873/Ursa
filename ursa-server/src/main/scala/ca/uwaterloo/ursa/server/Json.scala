package ca.uwaterloo.ursa.server

import scala.collection.mutable.ArrayBuffer

//a tiny json reader and writer so the server needs no extra dependency
//parsed values are Map[String, Any], Seq[Any], String, Double, Boolean or null
//written values may also be Int, Long, Option and Array
object Json {

  //the reader recurses once per level, so hostile nesting would overflow the stack
  private val maxDepth = 100

  def parse(text: String): Any = {
    val parser = new Parser(text)
    val value = parser.readValue()
    parser.skipSpaces()
    if (!parser.atEnd) {
      throw new IllegalArgumentException("trailing characters in json")
    }
    value
  }

  def write(value: Any): String = {
    val out = new StringBuilder()
    writeValue(value, out)
    out.toString
  }

  def quote(text: String): String = {
    val out = new StringBuilder()
    writeString(text, out)
    out.toString
  }

  private def writeValue(value: Any, out: StringBuilder): Unit = {
    value match {
      case null => out.append("null")
      case None => out.append("null")
      case Some(inner) => writeValue(inner, out)
      case s: String => writeString(s, out)
      case b: Boolean => out.append(b.toString)
      case d: Double =>
        if (d.isNaN || d.isInfinite) out.append("null") else out.append(numberText(d))
      case f: Float => writeValue(f.toDouble, out)
      case i: Int => out.append(i.toString)
      case l: Long => out.append(l.toString)
      case m: scala.collection.Map[_, _] =>
        out.append("{")
        var first = true
        m.foreach { case (k, v) =>
          if (!first) out.append(",")
          first = false
          writeString(k.toString, out)
          out.append(":")
          writeValue(v, out)
        }
        out.append("}")
      case a: Array[_] => writeValue(a.toSeq, out)
      case s: Iterable[_] =>
        out.append("[")
        var first = true
        s.foreach(v => {
          if (!first) out.append(",")
          first = false
          writeValue(v, out)
        })
        out.append("]")
      case other => writeString(other.toString, out)
    }
  }

  private def numberText(d: Double): String = {
    if (d == math.rint(d) && math.abs(d) < 1e15) d.toLong.toString else d.toString
  }

  private def writeString(text: String, out: StringBuilder): Unit = {
    out.append('"')
    text.foreach {
      case '"' => out.append("\\\"")
      case '\\' => out.append("\\\\")
      case '\n' => out.append("\\n")
      case '\r' => out.append("\\r")
      case '\t' => out.append("\\t")
      case c if c < ' ' => out.append("\\u%04x".format(c.toInt))
      case c => out.append(c)
    }
    out.append('"')
  }

  private class Parser(text: String) {
    private var pos = 0
    private var depth = 0

    def atEnd: Boolean = pos >= text.length

    def skipSpaces(): Unit = {
      while (pos < text.length && Character.isWhitespace(text.charAt(pos))) pos += 1
    }

    def readValue(): Any = {
      skipSpaces()
      if (atEnd) throw new IllegalArgumentException("unexpected end of json")
      text.charAt(pos) match {
        case '{' => nested(readObject())
        case '[' => nested(readArray())
        case '"' => readString()
        case 't' => readWord("true", true)
        case 'f' => readWord("false", false)
        case 'n' => readWord("null", null)
        case _ => readNumber()
      }
    }

    private def nested(read: => Any): Any = {
      depth += 1
      if (depth > maxDepth) throw new IllegalArgumentException("json is nested deeper than " + maxDepth)
      val value = read
      depth -= 1
      value
    }

    private def readWord(word: String, value: Any): Any = {
      if (!text.startsWith(word, pos)) throw new IllegalArgumentException("bad json at " + pos)
      pos += word.length
      value
    }

    private def readNumber(): Double = {
      val start = pos
      while (pos < text.length && "+-.eE0123456789".indexOf(text.charAt(pos)) >= 0) pos += 1
      if (start == pos) throw new IllegalArgumentException("bad json at " + pos)
      text.substring(start, pos).toDouble
    }

    private def readObject(): Map[String, Any] = {
      pos += 1
      val map = scala.collection.mutable.LinkedHashMap[String, Any]()
      skipSpaces()
      if (pos < text.length && text.charAt(pos) == '}') {
        pos += 1
        return map.toMap
      }
      var done = false
      while (!done) {
        skipSpaces()
        val key = readString()
        skipSpaces()
        expect(':')
        map(key) = readValue()
        skipSpaces()
        if (pos < text.length && text.charAt(pos) == ',') {
          pos += 1
        } else {
          expect('}')
          done = true
        }
      }
      map.toMap
    }

    private def readArray(): Seq[Any] = {
      pos += 1
      val items = new ArrayBuffer[Any]()
      skipSpaces()
      if (pos < text.length && text.charAt(pos) == ']') {
        pos += 1
        return items.toSeq
      }
      var done = false
      while (!done) {
        items += readValue()
        skipSpaces()
        if (pos < text.length && text.charAt(pos) == ',') {
          pos += 1
        } else {
          expect(']')
          done = true
        }
      }
      items.toSeq
    }

    private def expect(c: Char): Unit = {
      if (pos >= text.length || text.charAt(pos) != c) {
        throw new IllegalArgumentException("expected " + c + " at " + pos)
      }
      pos += 1
    }

    private def readString(): String = {
      expect('"')
      val out = new StringBuilder()
      var done = false
      while (!done) {
        if (pos >= text.length) throw new IllegalArgumentException("unterminated string")
        val c = text.charAt(pos)
        pos += 1
        if (c == '"') {
          done = true
        } else if (c == '\\') {
          if (pos >= text.length) throw new IllegalArgumentException("unterminated string")
          val e = text.charAt(pos)
          pos += 1
          e match {
            case 'n' => out.append('\n')
            case 't' => out.append('\t')
            case 'r' => out.append('\r')
            case 'b' => out.append('\b')
            case 'f' => out.append('\f')
            case 'u' =>
              out.append(Integer.parseInt(text.substring(pos, pos + 4), 16).toChar)
              pos += 4
            case other => out.append(other)
          }
        } else {
          out.append(c)
        }
      }
      out.toString
    }
  }
}
