package lib

import com.gu.mediaservice.model.Instance
import org.scanamo._
import org.scanamo.syntax._
import org.scanamo.generic.auto._
import model.StatusType.{Prepared, Queued}
import model.{StatusType, UploadStatus, UploadStatusRecord}
import software.amazon.awssdk.services.dynamodb.{DynamoDbAsyncClient, DynamoDbAsyncClientBuilder}

import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future

object UploadStatusTable {
  private[lib] val isPrepared = "status" === (Prepared: StatusType)
}

class UploadStatusTable(config: ImageLoaderConfig) {

  val client = config.withAWSCredentials(DynamoDbAsyncClient.builder()).build()
  val scanamo = ScanamoAsync(client)
  private val uploadStatusTable = Table[UploadStatusRecord](config.uploadStatusTable)

  def getStatus(imageId: String)(implicit instance: Instance) = {
    scanamo.exec(uploadStatusTable.get("instance" === instance.id and "id" === imageId))
  }

  def setStatus(uploadStatus: UploadStatusRecord): Future[Unit] = {
    scanamo.exec(uploadStatusTable.put(uploadStatus))
  }

  def updateStatus(imageId: String, updateStatus: UploadStatus)(implicit instance: Instance) = {
    val updateExpression = updateStatus.errorMessage match {
      case Some(error) => set("status", updateStatus.status) and set("errorMessage", error)
      case None => set("status", updateStatus.status)
    }
    val uploadStatusTableWithCondition =
      if(updateStatus.status == Queued) // can only transition to Queued status from Prepared status
        uploadStatusTable.when(attributeExists("id") and attributeExists("instance") and UploadStatusTable.isPrepared)
      else
        uploadStatusTable.when(attributeExists("id") and attributeExists("instance"))

    scanamo.exec(
      uploadStatusTableWithCondition
        .update(
          "id" === imageId and "instance" === instance.id,
          update = updateExpression
        )
    )
  }

  def queryByUser(user: String)(implicit instance: Instance): Future[List[UploadStatusRecord]] = {
    scanamo.exec(uploadStatusTable.query("instance" === instance.id)).map {
      case Nil => List.empty[UploadStatusRecord]
      case recordsAndErrors => {
        recordsAndErrors
          .filter(item => item.isRight)
          .map(item => item.getOrElse(null))
          .filter(item => item.uploadedBy == user)
      }
    }
  }
}
