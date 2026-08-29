package auth

import com.gu.mediaservice.lib.aws.S3Bucket
import com.gu.mediaservice.lib.logging.GridLogging
import com.gu.mediaservice.lib.management.Management
import com.gu.mediaservice.lib.play.GridComponents
import com.gu.mediaservice.lib.telemetry.{DailyTelemetryScheduler, HMACClient, SecretsManager, Telemetry}
import play.api.ApplicationLoader.Context
import play.api.http.HttpConfiguration
import play.api.{Configuration, Environment}
import router.Routes

import java.net.http.HttpClient

class AuthComponents(context: Context) extends GridComponents(context, new AuthConfig(_)) with GridLogging {
  final override lazy val httpConfiguration = AuthHttpConfig(configuration, context.environment)

  final override val buildInfo = utils.buildinfo.BuildInfo

  val controller = new AuthController(auth, providers, config, controllerComponents, authorisation)
  val permissionsAwareManagement = new Management(controllerComponents, buildInfo)

  if(config.telemetryEnabled) {
    SecretsManager.getSecret(config.telemtryHmacSecretName).filter(_.nonEmpty) match {
      case None => logger.error(s"Telemetry is enabled but secret ${config.telemtryHmacSecretName} could not be retrieved from AWS Secrets Manager")
      case Some(secret) =>
        logger.info("Telemetry is enabled")
        AuthTelemetry.start(providers.apiProvider, actorSystem.scheduler, applicationLifecycle) {
          val bucket = S3Bucket.fromConfig(configuration, "authentication.providers.machine.config.authKeyStoreBucket", config)
          val telemetry = new Telemetry(config, new HMACClient(secret), HttpClient.newHttpClient())
          new DailyTelemetryScheduler(bucket, config, telemetry, secret)
        }
    }
  } else {
    logger.info("Telemetry is disabled")
  }

  override val router = new Routes(httpErrorHandler, controller, permissionsAwareManagement)
}

object AuthHttpConfig {
  def apply(playConfig: Configuration, environment: Environment): HttpConfiguration = {
    val base = HttpConfiguration.fromConfiguration(playConfig, environment)
    base.copy(session =
      base.session.copy(sameSite = None)
    )
  }
}
