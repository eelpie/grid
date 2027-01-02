package com.gu.mediaservice.model

import org.scalatest.funspec.AnyFunSpec
import org.scalatest.matchers.should.Matchers
import play.api.libs.json._
import play.api.mvc.QueryStringBindable

class MimeTypeTest extends AnyFunSpec with Matchers {
  it("should construct a mime type from a known string") {
    MimeType("image/jpeg") should be (Jpeg)
    MimeType("image/png") should be (Png)
    MimeType("image/tiff") should be (Tiff)
  }

  it("should raise an UnsupportedMimeTypeException with an unsupported mime type") {
    an [UnsupportedMimeTypeException] should be thrownBy MimeType("audio/mp3")
  }

  it("should be able to go to a string and back") {
    val mimeTypeString = Jpeg.toString
    mimeTypeString should be ("image/jpeg")
    MimeType(mimeTypeString) should be (Jpeg)
  }

  it("should have a name") {
    Jpeg.name should be ("image/jpeg")
    Png.name should be ("image/png")
    Tiff.name should be ("image/tiff")
    Webp.name should be ("image/webp")
  }

  it("should have a file extension") {
    Jpeg.fileExtension should be (".jpg")
    Png.fileExtension should be (".png")
    Tiff.fileExtension should be (".tiff")
    Webp.fileExtension should be (".webp")
  }

  it("should serialise to json") {
    Json.toJson(Jpeg.asInstanceOf[MimeType]) should be (JsString("image/jpeg"))
    Json.toJson(Png.asInstanceOf[MimeType]) should be (JsString("image/png"))
    Json.toJson(Tiff.asInstanceOf[MimeType]) should be (JsString("image/tiff"))
  }

  it("should deserialise from json") {
    JsString("image/jpeg").as[MimeType] should be (Jpeg)
    JsString("image/png").as[MimeType] should be (Png)
    JsString("image/tiff").as[MimeType] should be (Tiff)
    JsString("image/webp").as[MimeType] should be (Webp)
  }

  it("should raise an UnsupportedMimeTypeException when deserialising an unsupported mime type") {
    an [UnsupportedMimeTypeException] should be thrownBy JsString("audio/mp3").as[MimeType]
  }

  describe("query string binding") {
    val binder = implicitly[QueryStringBindable[MimeType]]

    it("should bind a known mime type") {
      binder.bind("mimeType", Map("mimeType" -> Seq("image/png"))) should be (Some(scala.util.Right(Png)))
    }

    it("should not bind when the parameter is absent") {
      binder.bind("mimeType", Map.empty) should be (None)
    }

    it("should return an error for an unsupported mime type") {
      binder.bind("mimeType", Map("mimeType" -> Seq("audio/mp3"))) should be (Some(scala.util.Left("Unsupported mime type for parameter mimeType")))
    }

    it("should unbind to the mime type name") {
      binder.unbind("mimeType", Avif) should be ("mimeType=image/avif")
    }
  }
}
