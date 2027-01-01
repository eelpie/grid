package model


import lib.AspectRatio
import play.api.libs.functional.syntax._
import play.api.libs.json._
import play.api.libs.json.Reads._

import com.gu.mediaservice.model._

import scala.util.Right


sealed trait ExportRequest {
  val uri: String
}

case class FullExportRequest(uri: String) extends ExportRequest

case class CropRequest(uri: String, bounds: Bounds, aspectRatio: Option[String]) extends ExportRequest


object ExportRequest {

  private val aspectRatioLike = """\d+:\d+""".r

  private val readCropRequest: Reads[CropRequest] = (
    (__ \ "source").read[String] ~
    __.read[Bounds] ~
    (__ \ "aspectRatio").readNullable[String](pattern(aspectRatioLike))
  )(CropRequest.apply _)

  private val readFullExportRequest: Reads[FullExportRequest] =
    (__ \ "source").read[String].map(FullExportRequest.apply)

  implicit val readExportRequest: Reads[ExportRequest] = Reads[ExportRequest](jsValue =>
    (jsValue \ "type").validate[String] match {
      case JsSuccess("crop", _) => readCropRequest.reads(jsValue)
      case JsSuccess("full", _) => readFullExportRequest.reads(jsValue)
      case _ => JsError("invalid type")
    }
  )

  def fromParameters(
                      uri: String,
                      width: Option[Int], height: Option[Int], x: Option[Int], y: Option[Int],
                    ): Either[String, ExportRequest] = {

    val mayBeWidthAndHeight = for {
      width <- width
      height <- height
    } yield {
      (width, height)
    }

    mayBeWidthAndHeight.map { widthAndHeight =>
      val requestedBounds = Bounds(x.getOrElse(0), y.getOrElse(0), widthAndHeight._1, widthAndHeight._2)
      Right(CropRequest(uri, requestedBounds, aspectRatio = None))
    }.getOrElse {
      Right(FullExportRequest(uri))
    }



    /*
        val suppliedBounds = Seq(x, y, width, height).flatten
  val inferredType = if (suppliedBounds.nonEmpty) "crop" else "full"

  exportType.getOrElse(inferredType) match {
    case "full" => Right(FullExportRequest(uri))
    case "crop" =>
      (x, y, width, height) match {
        case _ if !aspectRatio.forall(aspectRatioLike.matches(_)) =>
          Left("aspectRatio must be in the form width:height")
        case (Some(x), Some(y), Some(width), Some(height)) =>
          Right(CropRequest(uri, Bounds(x, y, width, height), aspectRatio))
        case _ =>
          Left("x, y, width and height are all required for a crop")
      }
    case _ => Left("invalid type")
     */
  }

  def boundsFill(dimensions: Dimensions): Bounds = Bounds(0, 0, dimensions.width, dimensions.height)

  def toCropSpec(cropRequest: ExportRequest, dimensions: Dimensions, orientationMetadata: Option[OrientationMetadata]): CropSpec = {
    val maybeRotation = orientationMetadata.map(_.orientationCorrection())
    cropRequest match {
      case FullExportRequest(uri)          =>
        CropSpec(
          uri,
          boundsFill(dimensions),
          AspectRatio.calculate(dimensions.width, dimensions.height).map(_.friendly),
          FullExport,
          rotation = maybeRotation
        )
      // Map "crop" that covers the whole image to a "full" export
      case CropRequest(uri, bounds, ratio) if bounds == boundsFill(dimensions)
      => CropSpec(uri, boundsFill(dimensions), ratio, FullExport, rotation = maybeRotation)
      case CropRequest(uri, bounds, ratio) => CropSpec(uri, bounds, ratio, CropExport, rotation = maybeRotation)
    }
  }

}
