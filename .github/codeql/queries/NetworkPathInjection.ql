/**
 * @name File path built from RTMP or AMF data
 * @description Using a value from an RTMP or AMF peer in a file path can let a client read or write files outside the
 *              application's directories.
 * @kind path-problem
 * @problem.severity error
 * @security-severity 7.5
 * @precision high
 * @id red5/network-path-injection
 * @tags security
 *       external/cwe/cwe-022
 */

import java
import semmle.code.java.dataflow.DataFlow
import semmle.code.java.dataflow.TaintTracking
import semmle.code.java.security.TaintedPathQuery as TaintedPath
import Red5Network

/** The standard path injection rule, starting from Red5's network input. */
module NetworkPathConfig implements DataFlow::ConfigSig {
  predicate isSource(DataFlow::Node source) { source instanceof Red5NetworkSource }

  predicate isSink(DataFlow::Node sink) { TaintedPath::TaintedPathConfig::isSink(sink) }

  predicate isBarrier(DataFlow::Node node) { TaintedPath::TaintedPathConfig::isBarrier(node) }

  predicate isAdditionalFlowStep(DataFlow::Node n1, DataFlow::Node n2) {
    TaintedPath::TaintedPathConfig::isAdditionalFlowStep(n1, n2)
  }
}

module NetworkPathFlow = TaintTracking::Global<NetworkPathConfig>;

import NetworkPathFlow::PathGraph

from NetworkPathFlow::PathNode source, NetworkPathFlow::PathNode sink
where NetworkPathFlow::flowPath(source, sink)
select sink.getNode(), source, sink, "This path depends on an $@.", source.getNode(),
  source.getNode().(Red5NetworkSource).describe()
