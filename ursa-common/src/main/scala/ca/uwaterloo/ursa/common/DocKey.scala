package ca.uwaterloo.ursa.common

//stable document id from a repo and a path
//hash is FNV-1a 64 over the UTF-8 bytes of repo + "/" + path
//the sign bit is cleared so the id is never negative, which the postings gaps need
object DocKey {

  val fnvOffset: Long = 0xcbf29ce484222325L
  val fnvPrime: Long = 0x100000001b3L

  def of(repo: String, path: String): Long = {
    val bytes = (repo + "/" + path).getBytes("UTF-8")
    fnv1a64(bytes) & Long.MaxValue
  }

  //the full 64 bit FNV-1a hash
  def fnv1a64(bytes: Array[Byte]): Long = {
    var hash = fnvOffset
    bytes.foreach(b => {
      hash = hash ^ (b & 0xff)
      hash = hash * fnvPrime
    })
    hash
  }
}
