/*
 * RED5 Open Source Media Server - https://github.com/Red5/ Copyright 2006-2023 by respective authors (see below). All rights reserved. Licensed under the Apache License, Version
 * 2.0 (the "License"); you may not use this file except in compliance with the License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0 Unless
 * required by applicable law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND,
 * either express or implied. See the License for the specific language governing permissions and limitations under the License.
 */

package org.red5.io.object;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.Date;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Vector;

import org.apache.commons.beanutils.BeanMap;
import org.red5.annotations.DontSerialize;
import org.red5.annotations.RemoteClass;
import org.red5.io.amf3.ByteArray;
import org.red5.io.amf3.IExternalizable;
import org.red5.io.utils.ObjectMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;

/**
 * The Serializer class writes data output and handles the data according to the core data types
 *
 * @author The Red5 Project
 * @author Luke Hubbard, Codegent Ltd (luke@codegent.com)
 * @author Harald Radi (harald.radi@nme.at)
 * @author Paul Gregoire (mondain@gmail.com)
 */
public class Serializer {

    /** Constant <code>log</code> */
    protected static Logger log = LoggerFactory.getLogger(Serializer.class);

    private Serializer() {
    }

    /**
     * Serializes output to a core data type object
     *
     * @param out
     *            Output writer
     * @param obj
     *            Object to serialize
     */
    public static void serialize(Output out, Object obj) {
        Serializer.serialize(out, null, null, null, obj);
    }

    /**
     * Serializes output to a core data type object
     *
     * @param out
     *            Output writer
     * @param field
     *            The field to serialize
     * @param getter
     *            The getter method if not a field
     * @param parent
     *            Parent object
     * @param obj
     *            Object to serialize
     */
    public static void serialize(Output out, Field field, Method getter, Object parent, Object obj) {
        // every value, members included, is written through here, so this bounds the nesting depth
        BaseOutput nested = (out instanceof BaseOutput) ? (BaseOutput) out : null;
        if (nested != null) {
            nested.enterNested();
        }
        try {
            serializeValue(out, field, getter, parent, obj);
        } finally {
            if (nested != null) {
                nested.exitNested();
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void serializeValue(Output out, Field field, Method getter, Object parent, Object obj) {
        if (obj == null) {
            log.trace("serialize null");
            out.writeNull();
            return;
        }
        // log types only, the values can be sensitive
        log.trace("serialize: {}", obj.getClass().getName());
        if (IExternalizable.class.isAssignableFrom(obj.getClass())) {
            // make sure all IExternalizable objects are serialized as objects
            log.trace("write externalizable");
            out.writeObject(obj);
        } else if (obj instanceof ByteArray) {
            // write ByteArray objects directly
            out.writeByteArray((ByteArray) obj);
        } else if (out.isCustom(obj)) {
            log.trace("write custom");
            // Write custom data
            out.writeCustom(obj);
        } else {
            if (writeBasic(out, obj)) {
                log.trace("Wrote as basic");
            } else if (obj.getClass().isArray() && obj.getClass().getComponentType().isPrimitive()) {
                log.trace("write array");
                out.writeArray(obj);
            } else if (obj instanceof Object[]) {
                log.trace("write object array");
                out.writeArray((Object[]) obj);
            } else if (obj instanceof Vector) {
                log.trace("write vector");
                // scan the vector to determine the generic type
                Vector<?> vector = (Vector<?>) obj;
                int ints = 0;
                int longs = 0;
                int dubs = 0;
                int nans = 0;
                for (Object o : vector) {
                    if (o instanceof Integer) {
                        ints++;
                    } else if (o instanceof Long) {
                        longs++;
                    } else if (o instanceof Number || o instanceof Double) {
                        dubs++;
                    } else {
                        nans++;
                    }
                }
                // look at the type counts
                if (nans > 0) {
                    // if we have non-number types, use object
                    out.writeVectorObject((Vector<Object>) obj);
                } else if (dubs == 0 && longs == 0) {
                    // no doubles or longs
                    out.writeVectorInt((Vector<Integer>) obj);
                } else if (dubs == 0 && ints == 0) {
                    // no doubles or ints
                    out.writeVectorUInt((Vector<Long>) obj);
                } else {
                    // handle any other types of numbers
                    out.writeVectorNumber((Vector<Double>) obj);
                }
            } else if (obj instanceof List<?>) {
                log.trace("write list");
                writeList(out, (List<?>) obj);
            } else if (obj instanceof Collection) {
                log.trace("write collection");
                out.writeArray((Collection<Object>) obj);
            } else if (obj instanceof Document) {
                writeDocument(out, (Document) obj);
            } else if (obj instanceof Iterator) {
                writeIterator(out, (Iterator<Object>) obj);
            } else if (writeObjectType(out, obj)) {
                log.trace("Wrote as object type");
            } else {
                log.trace("Unable to serialize: {}", obj.getClass().getName());
            }
        }
    }

    /**
     * Writes a primitive out as an object
     *
     * @param out
     *            Output writer
     * @param basic
     *            Primitive
     * @return boolean true if object was successfully serialized, false otherwise
     */
    @SuppressWarnings("rawtypes")
    protected static boolean writeBasic(Output out, Object basic) {
        if (basic == null) {
            out.writeNull();
        } else if (basic instanceof Boolean) {
            out.writeBoolean((Boolean) basic);
        } else if (basic instanceof Number) {
            out.writeNumber((Number) basic);
        } else if (basic instanceof String) {
            out.writeString((String) basic);
        } else if (basic instanceof Enum) {
            out.writeString(((Enum) basic).name());
        } else if (basic instanceof Date) {
            out.writeDate((Date) basic);
        } else {
            return false;
        }
        return true;
    }

    /**
     * Writes Lists out as a data type
     *
     * @param out
     *            Output write
     * @param listType
     *            List type
     * @return boolean true if object was successfully serialized, false otherwise
     */
    protected static boolean writeListType(Output out, Object listType) {
        log.trace("writeListType");
        if (listType instanceof List<?>) {
            writeList(out, (List<?>) listType);
        } else {
            return false;
        }
        return true;
    }

    /**
     * Writes a List out as an Object
     *
     * @param out
     *            Output writer
     * @param list
     *            List to write as Object
     */
    protected static void writeList(Output out, List<?> list) {
        if (!list.isEmpty()) {
            int size = list.size();
            // if its a small list, write it as an array
            if (size < 100) {
                out.writeArray(list);
                return;
            }
            // else we should check for lots of null values,
            // if there are over 80% then its probably best to do it as a map
            int nullCount = 0;
            for (int i = 0; i < size; i++) {
                if (list.get(i) == null) {
                    nullCount++;
                }
            }
            if (nullCount > (size * 0.8)) {
                out.writeMap(list);
            } else {
                out.writeArray(list);
            }
        } else {
            out.writeArray(new Object[] {});
        }
    }

    /**
     * Writes array (or collection) out as output Arrays, Collections, etc
     *
     * @param out
     *            Output object
     * @param arrType
     *            Array or collection type
     * @return true if the object has been written, otherwise false
     */
    @SuppressWarnings("all")
    protected static boolean writeArrayType(Output out, Object arrType) {
        log.trace("writeArrayType: {}", arrType);
        if (arrType.getClass().isArray() && arrType.getClass().getComponentType().isPrimitive()) {
            out.writeArray(arrType);
        } else if (arrType instanceof Object[]) {
            out.writeArray((Object[]) arrType);
        } else if (arrType instanceof Collection) {
            out.writeArray((Collection<Object>) arrType);
        } else if (arrType instanceof Iterator) {
            writeIterator(out, (Iterator<Object>) arrType);
        } else {
            return false;
        }
        return true;
    }

    /**
     * Writes an iterator out to the output
     *
     * @param out
     *            Output writer
     * @param it
     *            Iterator to write
     */
    protected static void writeIterator(Output out, Iterator<Object> it) {
        log.trace("writeIterator");
        // Create LinkedList of collection we iterate thru and write it out later
        LinkedList<Object> list = new LinkedList<Object>();
        while (it.hasNext()) {
            list.addLast(it.next());
        }
        // Write out collection
        out.writeArray(list);
    }

    /**
     * Writes an xml type out to the output
     *
     * @param out
     *            Output writer
     * @param xml
     *            XML
     * @return boolean true if object was successfully written, false otherwise
     */
    protected static boolean writeXMLType(Output out, Object xml) {
        log.trace("writeXMLType");
        // If it's a Document write it as Document
        if (xml instanceof Document) {
            writeDocument(out, (Document) xml);
        } else {
            return false;
        }
        return true;
    }

    /**
     * Writes a document to the output
     *
     * @param out
     *            Output writer
     * @param doc
     *            Document to write
     */
    protected static void writeDocument(Output out, Document doc) {
        out.writeXML(doc);
    }

    /**
     * Write typed object to the output
     *
     * @param out
     *            Output writer
     * @param obj
     *            Object type to write
     * @return true if the object has been written, otherwise false
     */
    @SuppressWarnings("all")
    protected static boolean writeObjectType(Output out, Object obj) {
        log.trace("writeObjectType: {}", obj.getClass().getName());
        if (obj instanceof ObjectMap || obj instanceof BeanMap) {
            out.writeObject((Map) obj);
        } else if (obj instanceof Map) {
            out.writeMap((Map) obj);
        } else if (obj instanceof RecordSet) {
            out.writeRecordSet((RecordSet) obj);
        } else {
            out.writeObject(obj);
        }
        return true;
    }

    /**
     * Checks whether the field should be serialized or not
     *
     * @param keyName
     *            key name
     * @param field
     *            The field to be serialized
     * @param getter
     *            Getter method for field
     * @return true if the field should be serialized, otherwise false
     */
    public static boolean serializeField(String keyName, Field field, Method getter) {
        log.trace("serializeField - keyName: {} field: {} method: {}", new Object[] { keyName, field, getter });
        // if "field" is a class or is transient, skip it
        if ("class".equals(keyName)) {
            return false;
        }
        if (field != null) {
            if (Modifier.isTransient(field.getModifiers())) {
                log.trace("Skipping {} because its transient", keyName);
                return false;
            } else if (field.isAnnotationPresent(DontSerialize.class)) {
                log.trace("Skipping {} because its marked with @DontSerialize", keyName);
                return false;
            }
        }
        if (getter != null && getter.isAnnotationPresent(DontSerialize.class)) {
            log.trace("Skipping {} because its marked with @DontSerialize", keyName);
            return false;
        }
        log.trace("Serialize field: {}", field);
        return true;
    }

    /**
     * Handles classes by name, also provides "shortened" class aliases where appropriate.
     *
     * @param objectClass
     *            class
     * @return class name for given object
     */
    public static String getClassName(Class<?> objectClass) {
        RemoteClass annotation = objectClass.getAnnotation(RemoteClass.class);
        if (annotation != null) {
            return annotation.alias();
        }
        String className = objectClass.getName();
        if (className.startsWith("org.red5.compatibility.")) {
            // Strip compatibility prefix from classname
            className = className.substring(23);
            if ("flex.messaging.messages.AsyncMessageExt".equals(className)) {
                className = "DSA";
            } else if ("flex.messaging.messages.CommandMessageExt".equals(className)) {
                className = "DSC";
            } else if ("flex.messaging.messages.AcknowledgeMessageExt".equals(className)) {
                className = "DSK";
            }
        }
        log.debug("Classname: {}", className);
        return className;
    }
}
