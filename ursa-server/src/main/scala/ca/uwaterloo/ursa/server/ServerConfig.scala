package ca.uwaterloo.ursa.server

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

  def fromEnv(env: Map[String, String]): ServerConfig = {
    def get(key: String, default: String): String = env.get(key).filter(_.nonEmpty).getOrElse(default)
    ServerConfig(
      host = get("HOST", "0.0.0.0"),
      port = get("PORT", "8080").toInt,
      indexDir = get("URSA_INDEX_DIR", "index"),
      rankWeight = get("URSA_RANK_WEIGHT", "1.0").toDouble,
      maxBodyBytes = get("URSA_MAX_BODY_BYTES", "20480").toInt,
      timeoutMillis = get("URSA_TIMEOUT_MS", "5000").toLong,
      ratePerMinute = get("URSA_RATE_PER_MIN", "120").toInt,
      trustProxy = get("URSA_TRUST_PROXY", "false").toBoolean,
      maxK = get("URSA_MAX_K", "50").toInt,
      demoOverlay = get("URSA_DEMO_OVERLAY", "true").toBoolean,
      //set by scripts/open-folder.sh, the index is the user's own folder and not public repositories
      ownFolder = get("URSA_OWN_FOLDER", "false").toBoolean
    )
  }
}
