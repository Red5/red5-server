/**
 * @name Red5 class can be created by an AMF client
 * @description Typed AMF objects name the class to create. A class of the server that the AMF class deny list does not
 *              cover can be created by any client, which can also set its properties.
 * @kind problem
 * @problem.severity error
 * @security-severity 8.1
 * @precision high
 * @id red5/amf-class-filter-gap
 * @tags security
 *       external/cwe/cwe-470
 *       external/cwe/cwe-502
 */

import java
import semmle.code.configfiles.ConfigFiles

/** Holds if the bundled deny list refuses class names starting with `prefix`. */
predicate deniedPrefix(string prefix) {
  exists(ConfigPair pair |
    pair.getFile()
        .getAbsolutePath()
        .matches("%/src/main/resources/org/red5/io/object/black-list.properties") and
    prefix = pair.getEffectiveName() and
    prefix != ""
  )
}

/** Holds if `Class.newInstance()` in the AMF decoder can create `c`. */
predicate creatable(Class c) {
  c.isPublic() and
  not c.isAbstract() and
  (c instanceof TopLevelType or c.isStatic()) and
  exists(Constructor ctor | ctor = c.getAConstructor() |
    ctor.getNumberOfParameters() = 0 and ctor.isPublic()
  )
}

from Class c, string name
where
  c.fromSource() and
  c.getFile().getAbsolutePath().matches("%/src/main/java/%") and
  name = c.getQualifiedName() and
  name.matches("org.red5.%") and
  // the only package that holds types clients are meant to send
  not name.matches("org.red5.compatibility.%") and
  creatable(c) and
  not exists(string prefix | deniedPrefix(prefix) and name.prefix(prefix.length()) = prefix)
select c,
  "AMF clients can create " + name +
    " and set its properties. Add its package to black-list.properties, or move it to org.red5.compatibility if clients should send it."
