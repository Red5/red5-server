/**
 * @name Allocation size taken from an RTMP or AMF peer
 * @description Allocating memory for a size a peer declares, without comparing it to a limit or to the bytes that
 *              arrived, lets a few bytes on the wire exhaust the heap.
 * @kind path-problem
 * @problem.severity warning
 * @security-severity 7.5
 * @precision high
 * @id red5/unbounded-network-allocation
 * @tags security
 *       external/cwe/cwe-770
 *       external/cwe/cwe-789
 */

import java
import semmle.code.java.controlflow.Guards
import semmle.code.java.dataflow.DataFlow
import semmle.code.java.dataflow.TaintTracking
import Red5Network

/** Holds if `g` proves an upper bound for `e` when it evaluates to `branch`. */
predicate upperBoundGuard(Guard g, Expr e, boolean branch) {
  exists(ComparisonExpr cmp | cmp = g |
    e = cmp.getLesserOperand() and branch = true
    or
    e = cmp.getGreaterOperand() and branch = false
  )
}

module AllocationConfig implements DataFlow::ConfigSig {
  predicate isSource(DataFlow::Node source) { source instanceof NetworkSize }

  predicate isSink(DataFlow::Node sink) {
    sink.asExpr() = any(ArrayCreationExpr a).getADimension()
    or
    exists(MethodCall mc | sink.asExpr() = mc.getArgument(0) |
      mc.getMethod().hasName(["allocate", "allocateDirect"]) and
      mc.getMethod()
          .getDeclaringType()
          .hasQualifiedName(["org.apache.mina.core.buffer", "java.nio"], ["IoBuffer", "ByteBuffer"])
    )
    or
    exists(MethodCall mc | sink.asExpr() = mc.getArgument(1) |
      mc.getMethod().hasQualifiedName("java.lang.reflect", "Array", "newInstance")
    )
    or
    exists(ClassInstanceExpr new | sink.asExpr() = new.getArgument(0) |
      new.getConstructor().getParameterType(0).hasName("int") and
      new.getConstructedType().getPackage().hasName(["java.util", "java.util.concurrent"])
    )
  }

  // AMF3 packs flags into the low bits of a length, so sizes are shifted before they are used
  predicate isAdditionalFlowStep(DataFlow::Node n1, DataFlow::Node n2) {
    exists(BinaryExpr e | n2.asExpr() = e and n1.asExpr() = e.getAnOperand() |
      e instanceof AddExpr or
      e instanceof SubExpr or
      e instanceof MulExpr or
      e instanceof LeftShiftExpr or
      e instanceof RightShiftExpr or
      e instanceof UnsignedRightShiftExpr
    )
    or
    exists(AssignOp e | n2.asExpr() = e and n1.asExpr() = [e.getDest(), e.getRhs()] |
      e instanceof AssignAddExpr or
      e instanceof AssignSubExpr or
      e instanceof AssignMulExpr or
      e instanceof AssignLeftShiftExpr or
      e instanceof AssignRightShiftExpr or
      e instanceof AssignUnsignedRightShiftExpr
    )
  }

  predicate isBarrier(DataFlow::Node node) {
    node = DataFlow::BarrierGuard<upperBoundGuard/3>::getABarrierNode()
    or
    exists(MethodCall mc | mc = node.asExpr() |
      mc.getMethod().hasQualifiedName("java.lang", "Math", "min")
      or
      mc.getMethod().hasQualifiedName("org.red5.io.object", "BaseInput", "checkCount")
    )
    or
    // checkCount throws when the count is too large, so uses after the call are bounded
    exists(MethodCall check, VarAccess checked, VarAccess use |
      check.getMethod().hasQualifiedName("org.red5.io.object", "BaseInput", "checkCount") and
      checked = check.getArgument(0) and
      use = node.asExpr() and
      use.getVariable() = checked.getVariable() and
      check.getBasicBlock().dominates(use.getBasicBlock()) and
      check.getLocation().getEndLine() < use.getLocation().getStartLine()
    )
  }
}

module AllocationFlow = TaintTracking::Global<AllocationConfig>;

import AllocationFlow::PathGraph

from AllocationFlow::PathNode source, AllocationFlow::PathNode sink
where AllocationFlow::flowPath(source, sink)
select sink.getNode(), source, sink, "This allocation uses a $@ that is not limited.",
  source.getNode(), "size sent by the peer"
