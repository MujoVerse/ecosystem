package dev.mujobots.controller.policy;

import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Reads only ONNX graph tensor signatures, without loading an inference runtime.
 * Field numbers follow onnx/onnx v1.19.1 onnx.proto3; operators are validated by ORT.
 */
public final class OnnxSignature {
    private OnnxSignature() {}
    private record Field(int number,long scalar,ByteBuffer bytes) {}
    private static long varint(ByteBuffer data) {
        long value=0;
        for(int shift=0;shift<64;shift+=7) {
            PolicySpec.check(data.hasRemaining(),"truncated ONNX varint");
            int b=Byte.toUnsignedInt(data.get());value|=(long)(b&127)<<shift;
            if((b&128)==0)return value;
        }
        throw new IllegalArgumentException("policy: invalid ONNX varint");
    }
    private static List<Field> fields(ByteBuffer message) {
        var data=message.duplicate();var result=new ArrayList<Field>();
        while(data.hasRemaining()) {
            long tag=varint(data);int number=(int)(tag>>>3),wire=(int)(tag&7);
            PolicySpec.check(number>0,"invalid ONNX field");
            if(wire==0)result.add(new Field(number,varint(data),null));
            else {
                long size=switch(wire) {
                    case 1 -> 8;case 2 -> varint(data);case 5 -> 4;
                    default -> throw new IllegalArgumentException("policy: invalid ONNX wire type");
                };
                PolicySpec.check(size>=0&&size<=data.remaining(),"truncated ONNX field");
                var bytes=data.slice();bytes.limit((int)size);data.position(data.position()+(int)size);
                result.add(new Field(number,0,bytes.asReadOnlyBuffer()));
            }
        }
        return result;
    }
    private static Field one(ByteBuffer message,int number) {
        var found=fields(message).stream().filter(f->f.number==number).toList();
        PolicySpec.check(found.size()==1,"ONNX missing/duplicate field "+number);return found.getFirst();
    }
    private static ByteBuffer message(ByteBuffer parent,int number) {
        var value=one(parent,number).bytes;PolicySpec.check(value!=null,"ONNX expected message");return value;
    }
    private static Map<String,Tensor> tensors(ByteBuffer graph,int number) {
        Map<String,Tensor> tensors=new LinkedHashMap<>();
        for(var field:fields(graph))if(field.number==number) {
            PolicySpec.check(field.bytes!=null,"ONNX expected ValueInfo");
            String name=StandardCharsets.UTF_8.decode(message(field.bytes,1)).toString();
            var tensor=message(message(field.bytes,2),1);
            long dtype=one(tensor,1).scalar;
            var dimensions=fields(message(tensor,2)).stream().filter(f->f.number==1).toList();
            long[] shape=new long[dimensions.size()];
            for(int i=0;i<shape.length;i++) {
                PolicySpec.check(dimensions.get(i).bytes!=null,"ONNX expected dimension");
                var dimension=one(dimensions.get(i).bytes,1);
                PolicySpec.check(dimension.bytes==null&&dimension.scalar>0,"ONNX requires fixed positive dimensions");
                shape[i]=dimension.scalar;
            }
            PolicySpec.check(!name.isEmpty()&&tensors.put(name,new Tensor(dtype,shape))==null,"ONNX duplicate tensor name");
        }
        return tensors;
    }
    private record Tensor(long dtype,long[] shape) {}
    public static void validate(byte[] model,PolicySpec spec) {
        validate(model,spec,spec.network);
    }
    public static void validate(byte[] model,PolicySpec spec,com.google.gson.JsonObject network) {
        var graph=message(ByteBuffer.wrap(model),7);
        var shape=CyclicSpec.shape(network,"input_shape");
        long[] output=shape.length==1?new long[]{spec.actionWidth()}:new long[]{1,spec.actionWidth()};
        check(tensors(graph,11),PolicySpec.text(network,"input"),shape,"input");
        check(tensors(graph,12),PolicySpec.text(network,"output"),output,"output");
    }
    private static void check(Map<String,Tensor> tensors,String name,long[] shape,String direction) {
        PolicySpec.check(tensors.keySet().equals(Set.of(name)),"ONNX "+direction+" tensor names");
        Tensor tensor=tensors.get(name);
        PolicySpec.check(tensor.dtype==1,"ONNX "+direction+" dtype must be float32");
        PolicySpec.check(Arrays.equals(tensor.shape,shape),"ONNX "+direction+" shape");
    }
}
