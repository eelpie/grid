package com.gu.mediaservice.lib.auth

import com.gu.mediaservice.lib.BaseStore
import com.gu.mediaservice.lib.aws.{S3, S3Bucket}
import com.gu.mediaservice.lib.config.CommonConfig
import com.gu.mediaservice.model.Instance

import scala.concurrent.duration._
import scala.concurrent.{Await, ExecutionContext}
import scala.util.control.NonFatal

class KeyStore(bucket: S3Bucket, config: CommonConfig, s3: S3)(implicit ec: ExecutionContext)
  extends BaseStore[String, ApiAccessor](bucket, config, s3)(ec) {

  def lookupIdentity(key: String)(implicit instance: Instance): Option[ApiAccessor] = store.get().get(instance.id + "/" + key)

  def findKey(prefix: String)(implicit instance: Instance): Option[String] = s3.syncFindKey(bucket, prefix)

  def update(): Unit = {
    store.set(fetchAll)
  }

  private def fetchAll: Map[String, ApiAccessor] = {
    val objects = Await.result(s3.listPaginating(bucket, None), 10.seconds)
    logger.info(s"fetchAll found ${objects.size} objects")
    val keys = objects.map( s3Object => bucket.keyFromURL(s3Object.uri))
    keys.flatMap { key =>
      getS3Object(key).flatMap { content =>
        try Some(key -> ApiAccessor(content))
        catch {
          case NonFatal(_) =>
            logger.error("Skipping invalid API key configuration")
            None
        }
      }
    }.toMap
  }
}
