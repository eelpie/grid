import app.photofox.vipsffm.{Vips, VipsHelper}
import com.gu.mediaservice.GridClient
import com.gu.mediaservice.lib.aws.S3
import com.gu.mediaservice.lib.imaging.VipsImageOperations
import com.gu.mediaservice.lib.management.Management
import com.gu.mediaservice.lib.play.GridComponents
import controllers.CropperController
import lib.{CropStore, CropperConfig, CropperMetrics, Crops, Notifications}
import play.api.ApplicationLoader.Context
import router.Routes

class CropperComponents(context: Context) extends GridComponents(context, new CropperConfig(_)) {
  final override val buildInfo = utils.buildinfo.BuildInfo

  val store = new CropStore(config)
  val imageOperations = {
    Vips.init()
    VipsHelper.cache_set_max(0)
    new VipsImageOperations()
  }

  private val s3 = new S3(config)

  private val metrics = new CropperMetrics()

  val crops = new Crops(config, store, imageOperations, config.imageBucket, s3, metrics.recordCropGenerationDuration)
  val notifications = new Notifications(config)

  private val gridClient = GridClient(config.services, config.services.cropperBaseUri)(wsClient)

  val controller = new CropperController(auth, crops, store, notifications, config, controllerComponents, authorisation, gridClient, imageOperations, config.imageBucket, s3)
  val permissionsAwareManagement = new Management(controllerComponents, buildInfo)


  override lazy val router = new Routes(httpErrorHandler, controller, permissionsAwareManagement)
}
