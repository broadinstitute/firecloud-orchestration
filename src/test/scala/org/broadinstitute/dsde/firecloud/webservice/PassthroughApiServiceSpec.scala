package org.broadinstitute.dsde.firecloud.webservice

import akka.http.scaladsl.model.StatusCodes.OK
import akka.http.scaladsl.server.Route.{seal => sealRoute}
import org.broadinstitute.dsde.firecloud.mock.MockUtils
import org.broadinstitute.dsde.firecloud.service.BaseServiceSpec
import org.mockserver.integration.ClientAndServer
import org.mockserver.integration.ClientAndServer.startClientAndServer
import org.mockserver.model.ClearType
import org.mockserver.model.HttpRequest.request
import org.mockserver.verify.VerificationTimes

import scala.concurrent.ExecutionContext

class PassthroughApiServiceSpec extends BaseServiceSpec with PassthroughApiService {

  override val executionContext: ExecutionContext = scala.concurrent.ExecutionContext.Implicits.global

  private val cwdsServerPort = 8996
  override protected def cwdsBaseUrl: String = s"http://localhost:$cwdsServerPort"

  // stand-ins for cWDS and for Rawls (the target of the /api catch-all passthrough)
  var cwdsServer: ClientAndServer = _
  var rawlsServer: ClientAndServer = _

  private val allowedHostsJson = """[{"type":"http","host":"anvil.gi.ucsc.edu"}]"""
  private val sourcesJson =
    """[{"urls":[{"type":"s3","bucket":"pdc-pfb-files"}],"requirePrivateWorkspace":true,""" +
      """"requireProtectedDataPolicy":true,"requiredAuthDomainGroups":["federal_data_lockdown"]}]"""

  override def beforeAll(): Unit = {
    cwdsServer = startClientAndServer(cwdsServerPort)
    cwdsServer
      .when(request().withMethod("GET").withPath("/import/v1/allowed-hosts"))
      .respond(org.mockserver.model.HttpResponse.response().withStatusCode(OK.intValue).withBody(allowedHostsJson))
    cwdsServer
      .when(request().withMethod("GET").withPath("/import/v1/sources"))
      .respond(org.mockserver.model.HttpResponse.response().withStatusCode(OK.intValue).withBody(sourcesJson))

    rawlsServer = startClientAndServer(MockUtils.workspaceServerPort)
    rawlsServer.when(request()).respond(org.mockserver.model.HttpResponse.response().withStatusCode(OK.intValue))
  }

  override def afterAll(): Unit = {
    cwdsServer.stop()
    rawlsServer.stop()
  }

  before {
    cwdsServer.clear(request(), ClearType.LOG)
    rawlsServer.clear(request(), ClearType.LOG)
  }

  List(
    ("/api/import/allowed-hosts", "/import/v1/allowed-hosts", allowedHostsJson),
    ("/api/import/sources", "/import/v1/sources", sourcesJson)
  ) foreach { case (endpoint, cwdsPath, cwdsBody) =>
    s"GET $endpoint" - {
      s"passes through to cWDS $cwdsPath" in {
        Get(endpoint) ~> dummyAuthHeaders ~> sealRoute(passthroughRoutes) ~> check {
          status should equal(OK)
          responseAs[String] should equal(cwdsBody)
        }
        cwdsServer.verify(request().withMethod("GET").withPath(cwdsPath), VerificationTimes.once())
        rawlsServer.verify(request().withPath(endpoint), VerificationTimes.exactly(0))
      }
    }

    s"POST $endpoint" - {
      "is not forwarded to cWDS (only GET is)" in {
        Post(endpoint) ~> dummyAuthHeaders ~> sealRoute(passthroughRoutes) ~> check {
          status should equal(OK)
        }
        cwdsServer.verify(request().withPath(cwdsPath), VerificationTimes.exactly(0))
        rawlsServer.verify(request().withMethod("POST").withPath(endpoint), VerificationTimes.once())
      }
    }
  }

  "other /api/import requests" - {
    "still pass through to Rawls" in {
      Get("/api/import/other") ~> dummyAuthHeaders ~> sealRoute(passthroughRoutes) ~> check {
        status should equal(OK)
      }
      rawlsServer.verify(request().withMethod("GET").withPath("/api/import/other"), VerificationTimes.once())
    }
  }
}
