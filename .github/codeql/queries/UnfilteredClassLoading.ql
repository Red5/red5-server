/**
 * @name Class loaded by a name from an RTMP or AMF peer
 * @description Loading a class whose name comes from the network, without checking it against the AMF class filter, lets a
 *              client create arbitrary classes.
 * @kind path-problem
 * @problem.severity error
 * @security-severity 9.8
 * @precision high
 * @id red5/unfiltered-class-loading
 * @tags security
 *       external/cwe/cwe-470
 *       external/cwe/cwe-502
 */

import java
import semmle.code.java.controlflow.Guards
import semmle.code.java.dataflow.DataFlow
import semmle.code.java.dataflow.TaintTracking
import Red5Network

/** Holds if `g` is a call to the AMF class filter that accepts `e`. */
predicate classFilterGuard(Guard g, Expr e, boolean branch) {
  exists(MethodCall mc | mc = g |
    mc.getMethod().hasName("classAllowed") and
    mc.getMethod().getDeclaringType().getPackage().hasName("org.red5.io.object") and
    e = mc.getArgument(0) and
    branch = true
  )
}

module ClassLoadingConfig implements DataFlow::ConfigSig {
  predicate isSource(DataFlow::Node source) { source instanceof Red5NetworkSource }

  predicate isSink(DataFlow::Node sink) {
    exists(MethodCall mc | sink.asExpr() = mc.getArgument(0) |
      mc.getMethod().hasQualifiedName("java.lang", "Class", "forName")
      or
      mc.getMethod().hasName("loadClass") and
      mc.getMethod()
          .getDeclaringType()
          .getASourceSupertype*()
          .hasQualifiedName("java.lang", "ClassLoader") and
      // a class loader delegating to its parent would repeat the finding of its caller
      not mc.getEnclosingCallable()
          .getDeclaringType()
          .getASourceSupertype+()
          .hasQualifiedName("java.lang", "ClassLoader")
    )
  }

  predicate isBarrier(DataFlow::Node node) {
    node = DataFlow::BarrierGuard<classFilterGuard/3>::getABarrierNode()
    or
    // persisted objects start with a class name that the server wrote itself
    node.getEnclosingCallable()
        .getDeclaringType()
        .getPackage()
        .hasName("org.red5.server.persistence")
  }
}

module ClassLoadingFlow = TaintTracking::Global<ClassLoadingConfig>;

import ClassLoadingFlow::PathGraph

from ClassLoadingFlow::PathNode source, ClassLoadingFlow::PathNode sink
where ClassLoadingFlow::flowPath(source, sink)
select sink.getNode(), source, sink,
  "This class name comes from an $@ and is not checked by the AMF class filter.", source.getNode(),
  source.getNode().(Red5NetworkSource).describe()
