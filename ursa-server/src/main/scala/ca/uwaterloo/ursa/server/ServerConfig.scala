package ca.uwaterloo.ursa.server

import scala.util.Try

//settings read from environment variables
case class ServerConfig(host: String,
                        port: Int,
                        indexDir: String,
                        rankWeight: Double,
                        maxBodyBytes: Int,
                        timeoutMillis: Long,
                        ratePerMinute: Int,
                        trustProxy: Boolean,
                        maxK: Int,
                        demoOverlay: Boolean = true,
                        ownFolder: Boolean = false)

object ServerConfig {

  //throws IllegalArgumentException naming the variable that holds a bad value
  def fromEnv(env: Map[String, String]): ServerConfig = {
    def get(key: String, default: String): String = env.get(key).filter(_.nonEmpty).getOrElse(default)
    def read[T](key: String, default: String, expected: String)(parse: String => Option[T]): T = {
      val text = get(key, default)
      parse(text).getOrElse(throw new IllegalArgumentException(key + " must be " + expected + ", not " + text))
    }
    def positive(key: String, default: String): Int =
      read(key, default, "a whole number above 0")(v => Try(v.toInt).toOption.filter(_ > 0))
    def flag(key: String, default: String): Boolean =
      read(key, default, "true or false")(v => Try(v.toBoolean).toOption)
    ServerConfig(
      host = get("HOST", "0.0.0.0"),
      port = read("PORT", "8080", "a number from 0 to 65535")(v => Try(v.toInt).toOption.filter(p => p >= 0 && p <= 65535)),
      indexDir = get("URSA_INDEX_DIR", "index"),
      rankWeight = read("URSA_RANK_WEIGHT", "1.0", "a number, 0 or more")(v =>
        Try(v.toDouble).toOption.filter(w => w >= 0 && !w.isInfinite)),
      maxBodyBytes = positive("URSA_MAX_BODY_BYTES", "20480"),
      timeoutMillis = read("URSA_TIMEOUT_MS", "5000", "a whole number above 0")(v => Try(v.toLong).toOption.filter(_ > 0)),
      ratePerMinute = positive("URSA_RATE_PER_MIN", "120"),
      trustProxy = flag("URSA_TRUST_PROXY", "false"),
      maxK = positive("URSA_MAX_K", "50"),
      demoOverlay = flag("URSA_DEMO_OVERLAY", "true"),
      //set by scripts/open-folder.sh, the index is the user's own folder and not public repositories
      ownFolder = flag("URSA_OWN_FOLDER", "false")
    )
  }
}
