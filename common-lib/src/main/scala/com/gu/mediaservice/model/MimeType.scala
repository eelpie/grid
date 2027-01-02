package com.gu.mediaservice.model

import com.gu.mediaservice.lib.logging.GridLogging
import play.api.libs.json._
import play.api.mvc.QueryStringBindable

class UnsupportedMimeTypeException(val mimeType: String) extends Exception

sealed trait MimeType {
  def name: String = this match {
    case Jpeg => "image/jpeg"
    case Png => "image/png"
    case Tiff => "image/tiff"
    case Heif => "image/heif"
    case Webp => "image/webp"
    case Avif => "image/avif"
  }

  def fileExtension: String = s".${name.split('/').reverse.head}"

  override def toString: String = this.name
}

object MimeType extends GridLogging {
  def apply(value: String): MimeType = value.toLowerCase match {
    case "image/jpeg" => Jpeg
    case "image/png" => Png
    case "image/tiff" => Tiff
    case "image/heif" => Heif
    case "image/heic" => Heif
    case "image/webp" => Webp
    case "image/avif" => Avif

    case _ =>
      logger.warn(s"Unsupported mime type $value")
      throw new UnsupportedMimeTypeException(value)
  }

  implicit val reads: Reads[MimeType] = JsPath.read[String].map(MimeType(_))

  implicit val writer: Writes[MimeType] = (mimeType: MimeType) => JsString(mimeType.toString)

  implicit val queryStringBindable: QueryStringBindable[MimeType] = new QueryStringBindable.Parsing[MimeType](
    MimeType(_),
    _.name,
    (key, _) => s"Unsupported mime type for parameter $key"
  )
}

object Jpeg extends MimeType {
  override def fileExtension: String = ".jpg"
}

object Png extends MimeType
object Tiff extends MimeType
object Heif extends MimeType
object Webp extends MimeType
object Avif extends MimeType
