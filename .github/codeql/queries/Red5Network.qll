/**
 * Models the data Red5 receives from RTMP and AMF peers. CodeQL's own models know about servlets and sockets, but not
 * about MINA buffers, the AMF decoders, or methods that clients call by name over RTMP.
 */

import java
import semmle.code.java.dataflow.DataFlow

/** An AMF0 or AMF3 decoder. */
class AmfInput extends RefType {
  AmfInput() { this.getASourceSupertype*().hasQualifiedName("org.red5.io.object", "Input") }
}

/** A MINA buffer. */
class MinaBuffer extends RefType {
  MinaBuffer() {
    this.getASourceSupertype*().hasQualifiedName("org.apache.mina.core.buffer", "IoBuffer")
  }
}

/** A value that an RTMP or AMF peer controls. */
abstract class Red5NetworkSource extends DataFlow::Node {
  /** Gets a short description for use in alert messages. */
  abstract string describe();
}

/** A value returned by an AMF decoder. */
private class AmfValue extends Red5NetworkSource {
  AmfValue() {
    exists(MethodCall mc, Method m | mc = this.asExpr() and m = mc.getMethod() |
      m.getDeclaringType() instanceof AmfInput and
      m.getName()
          .regexpMatch("getString|readString|readPropertyName|readAMF3String|readKeyValues|read(Object|Map|Array|Custom)")
      or
      m.hasQualifiedName("org.red5.io.object", "Deserializer", "deserialize")
    )
  }

  override string describe() { result = "AMF value" }
}

/** The method name, service name or arguments of a call made by a client. */
private class ServiceCallValue extends Red5NetworkSource {
  ServiceCallValue() {
    exists(MethodCall mc, Method m | mc = this.asExpr() and m = mc.getMethod() |
      m.getDeclaringType()
          .getASourceSupertype*()
          .hasQualifiedName("org.red5.server.api.service", "IServiceCall") and
      m.hasName(["getServiceMethodName", "getServiceName", "getArguments"])
      or
      m.getDeclaringType()
          .getASourceSupertype*()
          .hasQualifiedName("org.red5.server.api", "IConnection") and
      m.hasName("getConnectParams")
    )
  }

  override string describe() { result = "RTMP call value" }
}

/** A string argument of a stream command (play, publish, ...), which clients invoke by name through reflection. */
private class StreamCommandArgument extends Red5NetworkSource {
  StreamCommandArgument() {
    exists(Parameter p, Method m | p = this.asParameter() and m = p.getCallable() |
      m.isPublic() and
      m.fromSource() and
      m.getDeclaringType()
          .getASourceSupertype+()
          .hasQualifiedName("org.red5.server.api.stream", "IStreamService") and
      p.getType() instanceof TypeString
    )
  }

  override string describe() { result = "RTMP stream command argument" }
}

/**
 * A number read from a peer that can be large enough to matter as a size. One and two byte reads are left out, since they
 * cannot exceed 64 KiB.
 */
class NetworkSize extends DataFlow::Node {
  NetworkSize() {
    exists(MethodCall mc, Method m | mc = this.asExpr() and m = mc.getMethod() |
      m.getDeclaringType() instanceof MinaBuffer and
      m.getName().regexpMatch("get(Int|Long|UnsignedInt|MediumInt|UnsignedMediumInt)") and
      mc.getEnclosingCallable()
          .getDeclaringType()
          .getPackage()
          .getName()
          .regexpMatch("org\\.red5\\.(io\\.(amf3?|object)|server\\.net|client\\.net)(\\..*)?")
      or
      m.getDeclaringType() instanceof AmfInput and
      m.hasName(["readU29", "readI29"])
    )
  }
}
