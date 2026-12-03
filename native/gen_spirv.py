#!/usr/bin/env python3
"""
Generate SPIR-V 1.0 binary compute shaders for BroCU Zero-Root Vulkan Compute.
Uses only SPIR-V 1.0 core instructions (BufferBlock + Uniform storage class)
for 100% compatibility across Qualcomm Adreno, ARM Mali/Immortalis, Samsung Xclipse,
and future Android 16+ Vulkan drivers.
"""
import struct
import sys


class SpvBuilder:
    # Opcodes (SPIR-V 1.0)
    OpNop = 0
    OpSource = 3
    OpName = 5
    OpMemberName = 6
    OpExtInstImport = 11
    OpMemoryModel = 14
    OpEntryPoint = 15
    OpExecutionMode = 16
    OpCapability = 17
    OpTypeVoid = 19
    OpTypeBool = 20
    OpTypeInt = 21
    OpTypeFloat = 22
    OpTypeVector = 23
    OpTypeArray = 28
    OpTypeRuntimeArray = 29
    OpTypeStruct = 30
    OpTypePointer = 32
    OpTypeFunction = 33
    OpConstant = 43
    OpFunction = 54
    OpFunctionEnd = 56
    OpVariable = 59
    OpLoad = 61
    OpStore = 62
    OpAccessChain = 65
    OpDecorate = 71
    OpMemberDecorate = 72
    OpCompositeExtract = 81
    OpIAdd = 128
    OpFAdd = 129
    OpFSub = 131
    OpIMul = 132
    OpFMul = 133
    OpShiftRightLogical = 194
    OpShiftLeftLogical = 196
    OpULessThan = 176
    OpControlBarrier = 224
    OpLoopMerge = 246
    OpSelectionMerge = 247
    OpLabel = 248
    OpBranch = 249
    OpBranchConditional = 250
    OpReturn = 253

    # Storage Classes
    SC_UniformConstant = 0
    SC_Input = 1
    SC_Uniform = 2
    SC_Output = 3
    SC_Workgroup = 4
    SC_PushConstant = 9
    SC_Function = 7

    # Decorations
    DEC_Block = 2
    DEC_BufferBlock = 3
    DEC_ArrayStride = 6
    DEC_BuiltIn = 11
    DEC_DescriptorSet = 34
    DEC_Binding = 33
    DEC_Offset = 35

    # BuiltIns
    BI_WorkgroupId = 26
    BI_LocalInvocationId = 27
    BI_GlobalInvocationId = 28

    def __init__(self):
        self.next_id = 1
        self.caps = []
        self.ext = []
        self.mem_model = []
        self.entry_points = []
        self.exec_modes = []
        self.debug = []
        self.annots = []
        self.types = []
        self.funcs = []

    def alloc_id(self):
        i = self.next_id
        self.next_id += 1
        return i

    @staticmethod
    def encode_str(s: str):
        b = s.encode("utf-8") + b"\x00"
        while len(b) % 4 != 0:
            b += b"\x00"
        return list(struct.unpack("<" + "I" * (len(b) // 4), b))

    @staticmethod
    def inst(opcode, *words):
        wc = 1 + len(words)
        return [(wc << 16) | opcode] + list(words)

    def emit(self, section, opcode, *words):
        section.extend(self.inst(opcode, *words))

    def float_bits(self, f: float) -> int:
        return struct.unpack("<I", struct.pack("<f", f))[0]

    def build(self):
        header = [
            0x07230203,  # Magic
            0x00010000,  # SPIR-V 1.0
            0x00000000,  # Generator
            self.next_id,  # Bound
            0x00000000,  # Schema
        ]
        return (
            header
            + self.caps
            + self.ext
            + self.mem_model
            + self.entry_points
            + self.exec_modes
            + self.debug
            + self.annots
            + self.types
            + self.funcs
        )


def build_matmul_tiled_16x16():
    """
    64x64 workgroup / 4x4 register-blocked shared-memory tiled FP32 GEMM: C = A * B
    Workgroup: 16x16 threads (256 threads), each thread computes a 4x4 output sub-tile!
    Tile K-depth = 16 -> tileA[64][16] (4 KB) + tileB[16][64] (4 KB) = 8 KB shared mem.
    PushConstant: { uint32_t N; } (N must be a multiple of 64)
    DescriptorSet 0:
      Binding 0: BufferBlock { float data[]; } A
      Binding 1: BufferBlock { float data[]; } B
      Binding 2: BufferBlock { float data[]; } C
    Dispatch: (N/64, N/64, 1)
    """
    b = SpvBuilder()
    b.emit(b.caps, b.OpCapability, 1)  # Shader
    b.emit(b.mem_model, b.OpMemoryModel, 0, 1)  # Logical, GLSL450

    main_id = b.alloc_id()
    gl_wg_id = b.alloc_id()
    gl_loc_id = b.alloc_id()

    b.emit(
        b.entry_points,
        b.OpEntryPoint,
        5,  # GLCompute
        main_id,
        *b.encode_str("main"),
        gl_wg_id,
        gl_loc_id,
    )
    b.emit(b.exec_modes, b.OpExecutionMode, main_id, 17, 16, 16, 1)  # LocalSize 16 16 1

    # Types
    t_void = b.alloc_id()
    t_func = b.alloc_id()
    t_bool = b.alloc_id()
    t_u32 = b.alloc_id()
    t_f32 = b.alloc_id()
    t_v3u32 = b.alloc_id()
    t_rta_f32 = b.alloc_id()
    t_buf_struct = b.alloc_id()
    t_push_struct = b.alloc_id()
    c_1024 = b.alloc_id()
    t_arr_1024_f32 = b.alloc_id()

    b.emit(b.types, b.OpTypeVoid, t_void)
    b.emit(b.types, b.OpTypeFunction, t_func, t_void)
    b.emit(b.types, b.OpTypeBool, t_bool)
    b.emit(b.types, b.OpTypeInt, t_u32, 32, 0)
    b.emit(b.types, b.OpTypeFloat, t_f32, 32)
    b.emit(b.types, b.OpTypeVector, t_v3u32, t_u32, 3)
    b.emit(b.types, b.OpTypeRuntimeArray, t_rta_f32, t_f32)
    b.emit(b.types, b.OpTypeStruct, t_buf_struct, t_rta_f32)
    b.emit(b.types, b.OpTypeStruct, t_push_struct, t_u32)

    # Constants
    c_u0 = b.alloc_id()
    c_u1 = b.alloc_id()
    c_u2 = b.alloc_id()
    c_u4 = b.alloc_id()
    c_u6 = b.alloc_id()
    c_u16 = b.alloc_id()
    c_u264 = b.alloc_id()
    c_f0 = b.alloc_id()
    c_u_offsets = [b.alloc_id() for _ in range(4)]

    b.emit(b.types, b.OpConstant, t_u32, c_u0, 0)
    b.emit(b.types, b.OpConstant, t_u32, c_u1, 1)
    b.emit(b.types, b.OpConstant, t_u32, c_u2, 2)
    b.emit(b.types, b.OpConstant, t_u32, c_u4, 4)
    b.emit(b.types, b.OpConstant, t_u32, c_u6, 6)
    b.emit(b.types, b.OpConstant, t_u32, c_u16, 16)
    b.emit(b.types, b.OpConstant, t_u32, c_1024, 1024)
    b.emit(b.types, b.OpConstant, t_u32, c_u264, 0x108)
    b.emit(b.types, b.OpConstant, t_f32, c_f0, b.float_bits(0.0))
    for i, cid in enumerate(c_u_offsets):
        b.emit(b.types, b.OpConstant, t_u32, cid, i * 16)

    b.emit(b.types, b.OpTypeArray, t_arr_1024_f32, t_f32, c_1024)

    # Pointer types
    p_in_v3u32 = b.alloc_id()
    p_uni_buf = b.alloc_id()
    p_uni_f32 = b.alloc_id()
    p_push_struct = b.alloc_id()
    p_push_u32 = b.alloc_id()
    p_wg_arr = b.alloc_id()
    p_wg_f32 = b.alloc_id()
    p_fn_u32 = b.alloc_id()
    p_fn_f32 = b.alloc_id()

    b.emit(b.types, b.OpTypePointer, p_in_v3u32, b.SC_Input, t_v3u32)
    b.emit(b.types, b.OpTypePointer, p_uni_buf, b.SC_Uniform, t_buf_struct)
    b.emit(b.types, b.OpTypePointer, p_uni_f32, b.SC_Uniform, t_f32)
    b.emit(b.types, b.OpTypePointer, p_push_struct, b.SC_PushConstant, t_push_struct)
    b.emit(b.types, b.OpTypePointer, p_push_u32, b.SC_PushConstant, t_u32)
    b.emit(b.types, b.OpTypePointer, p_wg_arr, b.SC_Workgroup, t_arr_1024_f32)
    b.emit(b.types, b.OpTypePointer, p_wg_f32, b.SC_Workgroup, t_f32)
    b.emit(b.types, b.OpTypePointer, p_fn_u32, b.SC_Function, t_u32)
    b.emit(b.types, b.OpTypePointer, p_fn_f32, b.SC_Function, t_f32)

    # Globals
    buf_a = b.alloc_id()
    buf_b = b.alloc_id()
    buf_c = b.alloc_id()
    push_var = b.alloc_id()
    tile_a = b.alloc_id()  # [64][16] -> r * 16 + k
    tile_b = b.alloc_id()  # [16][64] -> k * 64 + c

    b.emit(b.types, b.OpVariable, p_in_v3u32, gl_wg_id, b.SC_Input)
    b.emit(b.types, b.OpVariable, p_in_v3u32, gl_loc_id, b.SC_Input)
    b.emit(b.types, b.OpVariable, p_uni_buf, buf_a, b.SC_Uniform)
    b.emit(b.types, b.OpVariable, p_uni_buf, buf_b, b.SC_Uniform)
    b.emit(b.types, b.OpVariable, p_uni_buf, buf_c, b.SC_Uniform)
    b.emit(b.types, b.OpVariable, p_push_struct, push_var, b.SC_PushConstant)
    b.emit(b.types, b.OpVariable, p_wg_arr, tile_a, b.SC_Workgroup)
    b.emit(b.types, b.OpVariable, p_wg_arr, tile_b, b.SC_Workgroup)

    # Annotations
    b.emit(b.annots, b.OpDecorate, gl_wg_id, b.DEC_BuiltIn, b.BI_WorkgroupId)
    b.emit(b.annots, b.OpDecorate, gl_loc_id, b.DEC_BuiltIn, b.BI_LocalInvocationId)
    b.emit(b.annots, b.OpDecorate, t_rta_f32, b.DEC_ArrayStride, 4)
    b.emit(b.annots, b.OpDecorate, t_buf_struct, b.DEC_BufferBlock)
    b.emit(b.annots, b.OpMemberDecorate, t_buf_struct, 0, b.DEC_Offset, 0)
    b.emit(b.annots, b.OpDecorate, buf_a, b.DEC_DescriptorSet, 0)
    b.emit(b.annots, b.OpDecorate, buf_a, b.DEC_Binding, 0)
    b.emit(b.annots, b.OpDecorate, buf_b, b.DEC_DescriptorSet, 0)
    b.emit(b.annots, b.OpDecorate, buf_b, b.DEC_Binding, 1)
    b.emit(b.annots, b.OpDecorate, buf_c, b.DEC_DescriptorSet, 0)
    b.emit(b.annots, b.OpDecorate, buf_c, b.DEC_Binding, 2)
    b.emit(b.annots, b.OpDecorate, t_push_struct, b.DEC_Block)
    b.emit(b.annots, b.OpMemberDecorate, t_push_struct, 0, b.DEC_Offset, 0)

    # Function body
    b.emit(b.funcs, b.OpFunction, t_void, main_id, 0, t_func)
    lbl_entry = b.alloc_id()
    b.emit(b.funcs, b.OpLabel, lbl_entry)

    # 16 register accumulators acc[4][4] + loop vars t, k
    v_acc = [[b.alloc_id() for _ in range(4)] for _ in range(4)]
    for r in range(4):
        for c in range(4):
            b.emit(b.funcs, b.OpVariable, p_fn_f32, v_acc[r][c], b.SC_Function)
    v_t = b.alloc_id()
    v_k = b.alloc_id()
    b.emit(b.funcs, b.OpVariable, p_fn_u32, v_t, b.SC_Function)
    b.emit(b.funcs, b.OpVariable, p_fn_u32, v_k, b.SC_Function)

    # Load N
    ptr_n = b.alloc_id()
    val_n = b.alloc_id()
    b.emit(b.funcs, b.OpAccessChain, p_push_u32, ptr_n, push_var, c_u0)
    b.emit(b.funcs, b.OpLoad, t_u32, val_n, ptr_n)

    # Load wg = (wgx, wgy), loc = (lx, ly)
    vec_wg = b.alloc_id()
    wgx = b.alloc_id()
    wgy = b.alloc_id()
    b.emit(b.funcs, b.OpLoad, t_v3u32, vec_wg, gl_wg_id)
    b.emit(b.funcs, b.OpCompositeExtract, t_u32, wgx, vec_wg, 0)
    b.emit(b.funcs, b.OpCompositeExtract, t_u32, wgy, vec_wg, 1)

    vec_loc = b.alloc_id()
    lx = b.alloc_id()
    ly = b.alloc_id()
    b.emit(b.funcs, b.OpLoad, t_v3u32, vec_loc, gl_loc_id)
    b.emit(b.funcs, b.OpCompositeExtract, t_u32, lx, vec_loc, 0)
    b.emit(b.funcs, b.OpCompositeExtract, t_u32, ly, vec_loc, 1)

    # baseRow = wgy * 64; baseCol = wgx * 64; numTiles = N >> 4
    base_row = b.alloc_id()
    base_col = b.alloc_id()
    num_tiles = b.alloc_id()
    b.emit(b.funcs, b.OpShiftLeftLogical, t_u32, base_row, wgy, c_u6)
    b.emit(b.funcs, b.OpShiftLeftLogical, t_u32, base_col, wgx, c_u6)
    b.emit(b.funcs, b.OpShiftRightLogical, t_u32, num_tiles, val_n, c_u4)

    # Precompute the 4 local row indices (ly + 0,16,32,48) and 4 local col indices (lx + 0,16,32,48)
    # and their global row*N and global col values!
    loc_rows = []
    glob_row_n = []
    loc_cols = []
    glob_cols = []
    ta_row_base = []  # (ly + i*16) << 4
    for i in range(4):
        lr = b.alloc_id()
        gr = b.alloc_id()
        grn = b.alloc_id()
        trb = b.alloc_id()
        b.emit(b.funcs, b.OpIAdd, t_u32, lr, ly, c_u_offsets[i])
        b.emit(b.funcs, b.OpIAdd, t_u32, gr, base_row, lr)
        b.emit(b.funcs, b.OpIMul, t_u32, grn, gr, val_n)
        b.emit(b.funcs, b.OpShiftLeftLogical, t_u32, trb, lr, c_u4)
        loc_rows.append(lr)
        glob_row_n.append(grn)
        ta_row_base.append(trb)

        lc = b.alloc_id()
        gc = b.alloc_id()
        b.emit(b.funcs, b.OpIAdd, t_u32, lc, lx, c_u_offsets[i])
        b.emit(b.funcs, b.OpIAdd, t_u32, gc, base_col, lc)
        loc_cols.append(lc)
        glob_cols.append(gc)

    # ly64 = ly << 6 (for loading tileB[ly][lx + i*16])
    ly64 = b.alloc_id()
    b.emit(b.funcs, b.OpShiftLeftLogical, t_u32, ly64, ly, c_u6)

    # Zero accumulators & t = 0
    for r in range(4):
        for c in range(4):
            b.emit(b.funcs, b.OpStore, v_acc[r][c], c_f0)
    b.emit(b.funcs, b.OpStore, v_t, c_u0)

    # Outer tile loop
    lbl_t_hdr = b.alloc_id()
    lbl_t_body = b.alloc_id()
    lbl_t_cont = b.alloc_id()
    lbl_t_end = b.alloc_id()

    b.emit(b.funcs, b.OpBranch, lbl_t_hdr)
    b.emit(b.funcs, b.OpLabel, lbl_t_hdr)
    t_val = b.alloc_id()
    t_cmp = b.alloc_id()
    b.emit(b.funcs, b.OpLoad, t_u32, t_val, v_t)
    b.emit(b.funcs, b.OpULessThan, t_bool, t_cmp, t_val, num_tiles)
    b.emit(b.funcs, b.OpLoopMerge, lbl_t_end, lbl_t_cont, 0)
    b.emit(b.funcs, b.OpBranchConditional, t_cmp, lbl_t_body, lbl_t_end)

    b.emit(b.funcs, b.OpLabel, lbl_t_body)
    t16 = b.alloc_id()
    b.emit(b.funcs, b.OpShiftLeftLogical, t_u32, t16, t_val, c_u4)

    # Load 4 elements into tileA: tileA[(ly + i*16)*16 + lx] = A[glob_row[i]*N + t16 + lx]
    a_col = b.alloc_id()
    b.emit(b.funcs, b.OpIAdd, t_u32, a_col, t16, lx)
    for i in range(4):
        a_idx = b.alloc_id()
        p_a = b.alloc_id()
        v_a = b.alloc_id()
        ta_idx = b.alloc_id()
        p_ta = b.alloc_id()
        b.emit(b.funcs, b.OpIAdd, t_u32, a_idx, glob_row_n[i], a_col)
        b.emit(b.funcs, b.OpAccessChain, p_uni_f32, p_a, buf_a, c_u0, a_idx)
        b.emit(b.funcs, b.OpLoad, t_f32, v_a, p_a)
        b.emit(b.funcs, b.OpIAdd, t_u32, ta_idx, ta_row_base[i], lx)
        b.emit(b.funcs, b.OpAccessChain, p_wg_f32, p_ta, tile_a, ta_idx)
        b.emit(b.funcs, b.OpStore, p_ta, v_a)

    # Load 4 elements into tileB: tileB[ly*64 + (lx + i*16)] = B[(t16 + ly)*N + glob_col[i]]
    b_row = b.alloc_id()
    b_row_n = b.alloc_id()
    b.emit(b.funcs, b.OpIAdd, t_u32, b_row, t16, ly)
    b.emit(b.funcs, b.OpIMul, t_u32, b_row_n, b_row, val_n)
    for i in range(4):
        b_idx = b.alloc_id()
        p_b = b.alloc_id()
        v_b = b.alloc_id()
        tb_idx = b.alloc_id()
        p_tb = b.alloc_id()
        b.emit(b.funcs, b.OpIAdd, t_u32, b_idx, b_row_n, glob_cols[i])
        b.emit(b.funcs, b.OpAccessChain, p_uni_f32, p_b, buf_b, c_u0, b_idx)
        b.emit(b.funcs, b.OpLoad, t_f32, v_b, p_b)
        b.emit(b.funcs, b.OpIAdd, t_u32, tb_idx, ly64, loc_cols[i])
        b.emit(b.funcs, b.OpAccessChain, p_wg_f32, p_tb, tile_b, tb_idx)
        b.emit(b.funcs, b.OpStore, p_tb, v_b)

    # Barrier
    b.emit(b.funcs, b.OpControlBarrier, c_u2, c_u2, c_u264)

    # Inner loop k = 0..15: load 4 aVals + 4 bVals, compute 4x4 = 16 outer-product FMAs!
    b.emit(b.funcs, b.OpStore, v_k, c_u0)
    lbl_k_hdr = b.alloc_id()
    lbl_k_body = b.alloc_id()
    lbl_k_cont = b.alloc_id()
    lbl_k_end = b.alloc_id()

    b.emit(b.funcs, b.OpBranch, lbl_k_hdr)
    b.emit(b.funcs, b.OpLabel, lbl_k_hdr)
    k_val = b.alloc_id()
    k_cmp = b.alloc_id()
    b.emit(b.funcs, b.OpLoad, t_u32, k_val, v_k)
    b.emit(b.funcs, b.OpULessThan, t_bool, k_cmp, k_val, c_u16)
    b.emit(b.funcs, b.OpLoopMerge, lbl_k_end, lbl_k_cont, 0)
    b.emit(b.funcs, b.OpBranchConditional, k_cmp, lbl_k_body, lbl_k_end)

    b.emit(b.funcs, b.OpLabel, lbl_k_body)
    a_vals = []
    for r in range(4):
        idx = b.alloc_id()
        ptr = b.alloc_id()
        val = b.alloc_id()
        b.emit(b.funcs, b.OpIAdd, t_u32, idx, ta_row_base[r], k_val)
        b.emit(b.funcs, b.OpAccessChain, p_wg_f32, ptr, tile_a, idx)
        b.emit(b.funcs, b.OpLoad, t_f32, val, ptr)
        a_vals.append(val)

    k64 = b.alloc_id()
    b.emit(b.funcs, b.OpShiftLeftLogical, t_u32, k64, k_val, c_u6)
    b_vals = []
    for c in range(4):
        idx = b.alloc_id()
        ptr = b.alloc_id()
        val = b.alloc_id()
        b.emit(b.funcs, b.OpIAdd, t_u32, idx, k64, loc_cols[c])
        b.emit(b.funcs, b.OpAccessChain, p_wg_f32, ptr, tile_b, idx)
        b.emit(b.funcs, b.OpLoad, t_f32, val, ptr)
        b_vals.append(val)

    for r in range(4):
        for c in range(4):
            prod = b.alloc_id()
            old_acc = b.alloc_id()
            new_acc = b.alloc_id()
            b.emit(b.funcs, b.OpFMul, t_f32, prod, a_vals[r], b_vals[c])
            b.emit(b.funcs, b.OpLoad, t_f32, old_acc, v_acc[r][c])
            b.emit(b.funcs, b.OpFAdd, t_f32, new_acc, old_acc, prod)
            b.emit(b.funcs, b.OpStore, v_acc[r][c], new_acc)

    b.emit(b.funcs, b.OpBranch, lbl_k_cont)
    b.emit(b.funcs, b.OpLabel, lbl_k_cont)
    k_next = b.alloc_id()
    b.emit(b.funcs, b.OpIAdd, t_u32, k_next, k_val, c_u1)
    b.emit(b.funcs, b.OpStore, v_k, k_next)
    b.emit(b.funcs, b.OpBranch, lbl_k_hdr)

    b.emit(b.funcs, b.OpLabel, lbl_k_end)
    b.emit(b.funcs, b.OpControlBarrier, c_u2, c_u2, c_u264)

    b.emit(b.funcs, b.OpBranch, lbl_t_cont)
    b.emit(b.funcs, b.OpLabel, lbl_t_cont)
    t_next = b.alloc_id()
    b.emit(b.funcs, b.OpIAdd, t_u32, t_next, t_val, c_u1)
    b.emit(b.funcs, b.OpStore, v_t, t_next)
    b.emit(b.funcs, b.OpBranch, lbl_t_hdr)

    b.emit(b.funcs, b.OpLabel, lbl_t_end)
    # Write 4x4 output block to C
    for r in range(4):
        for c in range(4):
            c_idx = b.alloc_id()
            p_c = b.alloc_id()
            fin = b.alloc_id()
            b.emit(b.funcs, b.OpIAdd, t_u32, c_idx, glob_row_n[r], glob_cols[c])
            b.emit(b.funcs, b.OpAccessChain, p_uni_f32, p_c, buf_c, c_u0, c_idx)
            b.emit(b.funcs, b.OpLoad, t_f32, fin, v_acc[r][c])
            b.emit(b.funcs, b.OpStore, p_c, fin)

    b.emit(b.funcs, b.OpReturn)
    b.emit(b.funcs, b.OpFunctionEnd)
    return b.build()


def build_fma_throughput():
    """
    Peak FP32 FMA compute throughput shader (4 independent accumulators x 4 FMAs = 16 FMAs = 32 FLOPs/iter).
    PushConstant: { uint32_t count; uint32_t iters; }
    DescriptorSet 0:
      Binding 0: BufferBlock { float data[]; } inBuf
      Binding 1: BufferBlock { float data[]; } outBuf
    LocalSize: (256, 1, 1)
    """
    b = SpvBuilder()
    b.emit(b.caps, b.OpCapability, 1)  # Shader
    b.emit(b.mem_model, b.OpMemoryModel, 0, 1)  # Logical, GLSL450

    main_id = b.alloc_id()
    gl_glob_id = b.alloc_id()
    b.emit(b.entry_points, b.OpEntryPoint, 5, main_id, *b.encode_str("main"), gl_glob_id)
    b.emit(b.exec_modes, b.OpExecutionMode, main_id, 17, 256, 1, 1)

    t_void = b.alloc_id()
    t_func = b.alloc_id()
    t_bool = b.alloc_id()
    t_u32 = b.alloc_id()
    t_f32 = b.alloc_id()
    t_v3u32 = b.alloc_id()
    t_rta_f32 = b.alloc_id()
    t_buf_struct = b.alloc_id()
    t_push_struct = b.alloc_id()

    b.emit(b.types, b.OpTypeVoid, t_void)
    b.emit(b.types, b.OpTypeFunction, t_func, t_void)
    b.emit(b.types, b.OpTypeBool, t_bool)
    b.emit(b.types, b.OpTypeInt, t_u32, 32, 0)
    b.emit(b.types, b.OpTypeFloat, t_f32, 32)
    b.emit(b.types, b.OpTypeVector, t_v3u32, t_u32, 3)
    b.emit(b.types, b.OpTypeRuntimeArray, t_rta_f32, t_f32)
    b.emit(b.types, b.OpTypeStruct, t_buf_struct, t_rta_f32)
    b.emit(b.types, b.OpTypeStruct, t_push_struct, t_u32, t_u32)

    c_u0 = b.alloc_id()
    c_u1 = b.alloc_id()
    c_m1 = b.alloc_id()  # 0.999987f
    c_m2 = b.alloc_id()  # 1.000011f
    c_a1 = b.alloc_id()  # 0.000137f
    c_a2 = b.alloc_id()  # 0.000113f
    c_off1 = b.alloc_id()  # 0.1f
    c_off2 = b.alloc_id()  # 0.2f
    c_off3 = b.alloc_id()  # 0.3f

    b.emit(b.types, b.OpConstant, t_u32, c_u0, 0)
    b.emit(b.types, b.OpConstant, t_u32, c_u1, 1)
    b.emit(b.types, b.OpConstant, t_f32, c_m1, b.float_bits(0.999987))
    b.emit(b.types, b.OpConstant, t_f32, c_m2, b.float_bits(1.000011))
    b.emit(b.types, b.OpConstant, t_f32, c_a1, b.float_bits(0.000137))
    b.emit(b.types, b.OpConstant, t_f32, c_a2, b.float_bits(0.000113))
    b.emit(b.types, b.OpConstant, t_f32, c_off1, b.float_bits(0.1))
    b.emit(b.types, b.OpConstant, t_f32, c_off2, b.float_bits(0.2))
    b.emit(b.types, b.OpConstant, t_f32, c_off3, b.float_bits(0.3))

    p_in_v3u32 = b.alloc_id()
    p_uni_buf = b.alloc_id()
    p_uni_f32 = b.alloc_id()
    p_push_struct = b.alloc_id()
    p_push_u32 = b.alloc_id()
    p_fn_u32 = b.alloc_id()
    p_fn_f32 = b.alloc_id()

    b.emit(b.types, b.OpTypePointer, p_in_v3u32, b.SC_Input, t_v3u32)
    b.emit(b.types, b.OpTypePointer, p_uni_buf, b.SC_Uniform, t_buf_struct)
    b.emit(b.types, b.OpTypePointer, p_uni_f32, b.SC_Uniform, t_f32)
    b.emit(b.types, b.OpTypePointer, p_push_struct, b.SC_PushConstant, t_push_struct)
    b.emit(b.types, b.OpTypePointer, p_push_u32, b.SC_PushConstant, t_u32)
    b.emit(b.types, b.OpTypePointer, p_fn_u32, b.SC_Function, t_u32)
    b.emit(b.types, b.OpTypePointer, p_fn_f32, b.SC_Function, t_f32)

    buf_in = b.alloc_id()
    buf_out = b.alloc_id()
    push_var = b.alloc_id()

    b.emit(b.types, b.OpVariable, p_in_v3u32, gl_glob_id, b.SC_Input)
    b.emit(b.types, b.OpVariable, p_uni_buf, buf_in, b.SC_Uniform)
    b.emit(b.types, b.OpVariable, p_uni_buf, buf_out, b.SC_Uniform)
    b.emit(b.types, b.OpVariable, p_push_struct, push_var, b.SC_PushConstant)

    b.emit(b.annots, b.OpDecorate, gl_glob_id, b.DEC_BuiltIn, b.BI_GlobalInvocationId)
    b.emit(b.annots, b.OpDecorate, t_rta_f32, b.DEC_ArrayStride, 4)
    b.emit(b.annots, b.OpDecorate, t_buf_struct, b.DEC_BufferBlock)
    b.emit(b.annots, b.OpMemberDecorate, t_buf_struct, 0, b.DEC_Offset, 0)
    b.emit(b.annots, b.OpDecorate, buf_in, b.DEC_DescriptorSet, 0)
    b.emit(b.annots, b.OpDecorate, buf_in, b.DEC_Binding, 0)
    b.emit(b.annots, b.OpDecorate, buf_out, b.DEC_DescriptorSet, 0)
    b.emit(b.annots, b.OpDecorate, buf_out, b.DEC_Binding, 1)
    b.emit(b.annots, b.OpDecorate, t_push_struct, b.DEC_Block)
    b.emit(b.annots, b.OpMemberDecorate, t_push_struct, 0, b.DEC_Offset, 0)
    b.emit(b.annots, b.OpMemberDecorate, t_push_struct, 1, b.DEC_Offset, 4)

    b.emit(b.funcs, b.OpFunction, t_void, main_id, 0, t_func)
    lbl_entry = b.alloc_id()
    b.emit(b.funcs, b.OpLabel, lbl_entry)

    v_i = b.alloc_id()
    v_a = b.alloc_id()
    v_b = b.alloc_id()
    v_c = b.alloc_id()
    v_d = b.alloc_id()
    b.emit(b.funcs, b.OpVariable, p_fn_u32, v_i, b.SC_Function)
    b.emit(b.funcs, b.OpVariable, p_fn_f32, v_a, b.SC_Function)
    b.emit(b.funcs, b.OpVariable, p_fn_f32, v_b, b.SC_Function)
    b.emit(b.funcs, b.OpVariable, p_fn_f32, v_c, b.SC_Function)
    b.emit(b.funcs, b.OpVariable, p_fn_f32, v_d, b.SC_Function)

    p_cnt = b.alloc_id()
    p_itr = b.alloc_id()
    val_cnt = b.alloc_id()
    val_itr = b.alloc_id()
    b.emit(b.funcs, b.OpAccessChain, p_push_u32, p_cnt, push_var, c_u0)
    b.emit(b.funcs, b.OpAccessChain, p_push_u32, p_itr, push_var, c_u1)
    b.emit(b.funcs, b.OpLoad, t_u32, val_cnt, p_cnt)
    b.emit(b.funcs, b.OpLoad, t_u32, val_itr, p_itr)

    vec_g = b.alloc_id()
    gid = b.alloc_id()
    b.emit(b.funcs, b.OpLoad, t_v3u32, vec_g, gl_glob_id)
    b.emit(b.funcs, b.OpCompositeExtract, t_u32, gid, vec_g, 0)

    # if (gid < count)
    cmp_bounds = b.alloc_id()
    lbl_in = b.alloc_id()
    lbl_exit = b.alloc_id()
    b.emit(b.funcs, b.OpULessThan, t_bool, cmp_bounds, gid, val_cnt)
    b.emit(b.funcs, b.OpSelectionMerge, lbl_exit, 0)
    b.emit(b.funcs, b.OpBranchConditional, cmp_bounds, lbl_in, lbl_exit)

    b.emit(b.funcs, b.OpLabel, lbl_in)
    p_in = b.alloc_id()
    x0 = b.alloc_id()
    x1 = b.alloc_id()
    x2 = b.alloc_id()
    x3 = b.alloc_id()
    b.emit(b.funcs, b.OpAccessChain, p_uni_f32, p_in, buf_in, c_u0, gid)
    b.emit(b.funcs, b.OpLoad, t_f32, x0, p_in)
    b.emit(b.funcs, b.OpFAdd, t_f32, x1, x0, c_off1)
    b.emit(b.funcs, b.OpFAdd, t_f32, x2, x0, c_off2)
    b.emit(b.funcs, b.OpFAdd, t_f32, x3, x0, c_off3)
    b.emit(b.funcs, b.OpStore, v_a, x0)
    b.emit(b.funcs, b.OpStore, v_b, x1)
    b.emit(b.funcs, b.OpStore, v_c, x2)
    b.emit(b.funcs, b.OpStore, v_d, x3)
    b.emit(b.funcs, b.OpStore, v_i, c_u0)

    lbl_hdr = b.alloc_id()
    lbl_body = b.alloc_id()
    lbl_cont = b.alloc_id()
    lbl_end = b.alloc_id()
    b.emit(b.funcs, b.OpBranch, lbl_hdr)
    b.emit(b.funcs, b.OpLabel, lbl_hdr)
    iv = b.alloc_id()
    ic = b.alloc_id()
    b.emit(b.funcs, b.OpLoad, t_u32, iv, v_i)
    b.emit(b.funcs, b.OpULessThan, t_bool, ic, iv, val_itr)
    b.emit(b.funcs, b.OpLoopMerge, lbl_end, lbl_cont, 0)
    b.emit(b.funcs, b.OpBranchConditional, ic, lbl_body, lbl_end)

    b.emit(b.funcs, b.OpLabel, lbl_body)
    # 4 unrolled steps per loop x 4 accumulators = 16 FMAs = 32 FLOPs per iteration
    for var_id, mul_c, add_c, is_sub in [
        (v_a, c_m1, c_a1, False),
        (v_b, c_m2, c_a2, True),
        (v_c, c_m1, c_a2, False),
        (v_d, c_m2, c_a1, True),
    ]:
        cur = b.alloc_id()
        b.emit(b.funcs, b.OpLoad, t_f32, cur, var_id)
        for _ in range(4):
            m = b.alloc_id()
            n = b.alloc_id()
            b.emit(b.funcs, b.OpFMul, t_f32, m, cur, mul_c)
            b.emit(b.funcs, b.OpFSub if is_sub else b.OpFAdd, t_f32, n, m, add_c)
            cur = n
        b.emit(b.funcs, b.OpStore, var_id, cur)

    b.emit(b.funcs, b.OpBranch, lbl_cont)
    b.emit(b.funcs, b.OpLabel, lbl_cont)
    inext = b.alloc_id()
    b.emit(b.funcs, b.OpIAdd, t_u32, inext, iv, c_u1)
    b.emit(b.funcs, b.OpStore, v_i, inext)
    b.emit(b.funcs, b.OpBranch, lbl_hdr)

    b.emit(b.funcs, b.OpLabel, lbl_end)
    fa = b.alloc_id()
    fb = b.alloc_id()
    fc = b.alloc_id()
    fd = b.alloc_id()
    s1 = b.alloc_id()
    s2 = b.alloc_id()
    s3 = b.alloc_id()
    p_out = b.alloc_id()
    b.emit(b.funcs, b.OpLoad, t_f32, fa, v_a)
    b.emit(b.funcs, b.OpLoad, t_f32, fb, v_b)
    b.emit(b.funcs, b.OpLoad, t_f32, fc, v_c)
    b.emit(b.funcs, b.OpLoad, t_f32, fd, v_d)
    b.emit(b.funcs, b.OpFAdd, t_f32, s1, fa, fb)
    b.emit(b.funcs, b.OpFAdd, t_f32, s2, fc, fd)
    b.emit(b.funcs, b.OpFAdd, t_f32, s3, s1, s2)
    b.emit(b.funcs, b.OpAccessChain, p_uni_f32, p_out, buf_out, c_u0, gid)
    b.emit(b.funcs, b.OpStore, p_out, s3)
    b.emit(b.funcs, b.OpBranch, lbl_exit)

    b.emit(b.funcs, b.OpLabel, lbl_exit)
    b.emit(b.funcs, b.OpReturn)
    b.emit(b.funcs, b.OpFunctionEnd)
    return b.build()


def emit_header(out_path):
    matmul = build_matmul_tiled_16x16()
    fma = build_fma_throughput()
    with open(out_path, "w") as f:
        f.write("/* Auto-generated SPIR-V 1.0 compute shaders */\n")
        f.write("#pragma once\n#include <stdint.h>\n\n")
        for name, words in [("SPV_MATMUL_TILED_16X16", matmul), ("SPV_FMA_THROUGHPUT", fma)]:
            f.write(f"static const uint32_t {name}[] = {{\n")
            for i in range(0, len(words), 8):
                chunk = ", ".join(f"0x{w:08x}u" for w in words[i : i + 8])
                f.write(f"    {chunk},\n")
            f.write("};\n")
            f.write(f"static const uint32_t {name}_BYTES = {len(words) * 4}u;\n\n")
    print(f"Generated {out_path}: matmul={len(matmul)} words ({len(matmul)*4}B), fma={len(fma)} words ({len(fma)*4}B)")


if __name__ == "__main__":
    emit_header(sys.argv[1] if len(sys.argv) > 1 else "spirv_shaders.h")
