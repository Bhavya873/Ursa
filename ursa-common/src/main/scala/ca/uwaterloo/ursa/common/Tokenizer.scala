package ca.uwaterloo.ursa.common

import java.util.Locale

import scala.collection.mutable.ArrayBuffer

//splits source code text into lowercase search tokens
//an identifier is a run of letters, digits, underscores and hyphens
//every identifier is split on underscores, hyphens, camelCase and digit boundaries
//when an identifier has several parts, the full identifier is also emitted
//the full identifier is the lowercase identifier with the underscores and hyphens removed
//for example getHttpResponse_v2 gives get, http, response, v, 2, gethttpresponsev2
//a whole identifier that is a single non-digit character is dropped as noise
//tokens longer than 64 characters are dropped
object Tokenizer {

  val maxTokenLength = 64

  def tokenize(text: String): Seq[String] = {
    val tokens = new ArrayBuffer[String]()
    val identifiers = findIdentifiers(text)
    identifiers.foreach(identifier => {
      tokenizeIdentifier(identifier).foreach(token => tokens += token)
    })
    tokens.toSeq
  }

  //finds the runs of letters, digits, underscores and hyphens
  private def findIdentifiers(text: String): Seq[String] = {
    val identifiers = new ArrayBuffer[String]()
    val current = new StringBuilder()
    text.foreach(c => {
      if (isIdentifierChar(c)) {
        current.append(c)
      } else {
        addIdentifier(identifiers, current)
      }
    })
    addIdentifier(identifiers, current)
    identifiers.toSeq
  }

  private def addIdentifier(identifiers: ArrayBuffer[String], current: StringBuilder): Unit = {
    if (current.length > 0) {
      identifiers += current.toString
      current.clear()
    }
  }

  private def isIdentifierChar(c: Char): Boolean = {
    Character.isLetterOrDigit(c) || c == '_' || c == '-'
  }

  private def isSeparator(c: Char): Boolean = {
    c == '_' || c == '-'
  }

  //turns one identifier into its subtokens and its full form
  private def tokenizeIdentifier(identifier: String): Seq[String] = {
    val parts = splitIdentifier(identifier).map(part => part.toLowerCase(Locale.ROOT))
    val result = new ArrayBuffer[String]()
    if (parts.isEmpty) {
      //identifier was only separators
    } else if (parts.size == 1) {
      if (keepSingle(parts.head)) {
        result += parts.head
      }
    } else {
      parts.foreach(part => result += part)
      result += parts.mkString("")
    }
    result.filter(token => token.length <= maxTokenLength).toSeq
  }

  //a lone one character token is kept only when it is a digit
  private def keepSingle(token: String): Boolean = {
    if (token.length > 1) {
      true
    } else {
      Character.isDigit(token.charAt(0))
    }
  }

  //splits on separators, then on camelCase and digit boundaries
  private def splitIdentifier(identifier: String): Seq[String] = {
    val parts = new ArrayBuffer[String]()
    val pieces = identifier.split("[_-]+")
    pieces.foreach(piece => {
      if (piece.length > 0) {
        splitBoundaries(piece).foreach(part => parts += part)
      }
    })
    parts.toSeq
  }

  //cuts a piece where a lower to upper change, a digit change, or an acronym end happens
  private def splitBoundaries(piece: String): Seq[String] = {
    val parts = new ArrayBuffer[String]()
    var start = 0
    for (i <- 1 until piece.length) {
      if (isBoundary(piece, i)) {
        parts += piece.substring(start, i)
        start = i
      }
    }
    parts += piece.substring(start)
    parts.toSeq
  }

  private def isBoundary(piece: String, i: Int): Boolean = {
    val previous = piece.charAt(i - 1)
    val current = piece.charAt(i)
    if (Character.isDigit(previous) != Character.isDigit(current)) {
      true
    } else if (Character.isLowerCase(previous) && Character.isUpperCase(current)) {
      true
    } else if (Character.isUpperCase(previous) && Character.isUpperCase(current) &&
      i + 1 < piece.length && Character.isLowerCase(piece.charAt(i + 1))) {
      //acronym followed by a word, as in HTTPResponse
      true
    } else {
      false
    }
  }
}
