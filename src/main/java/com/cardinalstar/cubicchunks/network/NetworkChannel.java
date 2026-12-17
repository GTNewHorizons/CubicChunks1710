package com.cardinalstar.cubicchunks.network;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.concurrent.Future;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import com.cardinalstar.cubicchunks.CubicChunks;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.network.FMLEmbeddedChannel;
import cpw.mods.fml.common.network.FMLOutboundHandler;
import cpw.mods.fml.common.network.NetworkRegistry;
import cpw.mods.fml.common.network.internal.FMLProxyPacket;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.MessageToMessageCodec;

@SuppressWarnings("unused")
@ChannelHandler.Sharable
public class NetworkChannel extends MessageToMessageCodec<FMLProxyPacket, CCPacket> {

    private final EnumMap<Side, FMLEmbeddedChannel> channel;
    private final CCPacketEncoder<CCPacket>[] encoders;

    /** The name of the channel CubicChunks' packets are sent on. */
    static final String NAME = CubicChunks.MODID + "1";

    public static final NetworkChannel CHANNEL = new NetworkChannel();

    public NetworkChannel() {
        this.channel = NetworkRegistry.INSTANCE.newChannel(NAME, this, new HandlerShared());

        CCPacketEncoder<?>[] packetTypes = Arrays.stream(CCPacketEntry.values())
            .map(e -> e.encoder)
            .toArray(CCPacketEncoder[]::new);

        final int maxPacketID = Arrays.stream(packetTypes)
            .mapToInt(CCPacketEncoder::getPacketID)
            .max()
            .getAsInt();

        // noinspection unchecked
        this.encoders = new CCPacketEncoder[maxPacketID + 1];

        for (CCPacketEncoder<?> packetType : packetTypes) {
            int packetID = packetType.getPacketID();
            if (this.encoders[packetID] == null) {
                // noinspection unchecked
                this.encoders[packetID] = (CCPacketEncoder<CCPacket>) packetType;
            } else {
                throw new IllegalArgumentException("Duplicate Packet ID! " + packetID);
            }
        }
    }

    public static void init() {
        // forces this class to be loaded
    }

    @Override
    protected void encode(ChannelHandlerContext context, CCPacket packet, List<Object> output) {
        // FMLProxyPacket sends the whole backing array of its buffer and never releases it, so it gets a new array of
        // only the written bytes (Unpooled.copiedBuffer would allocate the copy from the pool as well); the pooled
        // buffer the packet is encoded into is released here
        ByteBuf buffer = PooledByteBufAllocator.DEFAULT.buffer();
        try {
            buffer.writeByte(packet.getPacketID());
            CCPacketEncoder<CCPacket> encoder = this.encoders[packet.getPacketID()];
            encoder.writePacket(new CCPacketBuffer(buffer), packet);

            byte[] data = new byte[buffer.readableBytes()];
            buffer.readBytes(data);
            output.add(
                new FMLProxyPacket(
                    Unpooled.wrappedBuffer(data),
                    context.channel()
                        .attr(NetworkRegistry.FML_CHANNEL)
                        .get()));
        } finally {
            buffer.release();
        }
    }

    @Override
    protected void decode(ChannelHandlerContext context, FMLProxyPacket proxyPacket, List<Object> output) {
        ByteBuf buffer;

        buffer = proxyPacket.payload();

        CCPacketEncoder<CCPacket> encoder = this.encoders[buffer.readByte()];
        CCPacket packet = encoder.readPacket(new CCPacketBuffer(buffer));
        if (packet instanceof PacketEncoderCube.PacketCube cube) {
            Future<NBTTagCompound> decoding = CubePredecoder.take(proxyPacket);
            if (decoding != null) packet = cube.withDecoded(decoding);
        }
        encoder.setINetHandler(proxyPacket.handler(), packet);
        output.add(packet);
    }

    public void sendToPlayer(CCPacket packet, EntityPlayerMP player) {
        if (packet == null) {
            CubicChunks.LOGGER.info("packet null");
            return;
        }
        if (player == null) {
            CubicChunks.LOGGER.info("player null");
            return;
        }
        this.channel.get(Side.SERVER)
            .attr(FMLOutboundHandler.FML_MESSAGETARGET)
            .set(FMLOutboundHandler.OutboundTarget.PLAYER);
        this.channel.get(Side.SERVER)
            .attr(FMLOutboundHandler.FML_MESSAGETARGETARGS)
            .set(player);
        this.channel.get(Side.SERVER)
            .writeAndFlush(packet);
    }

    public void sendToPlayerNoFlush(CCPacket packet, EntityPlayerMP player) {
        if (packet == null) {
            CubicChunks.LOGGER.info("packet null");
            return;
        }
        if (player == null) {
            CubicChunks.LOGGER.info("player null");
            return;
        }
        this.channel.get(Side.SERVER)
            .attr(FMLOutboundHandler.FML_MESSAGETARGET)
            .set(FMLOutboundHandler.OutboundTarget.PLAYER);
        this.channel.get(Side.SERVER)
            .attr(FMLOutboundHandler.FML_MESSAGETARGETARGS)
            .set(player);
        this.channel.get(Side.SERVER)
            .write(packet);
    }

    public void sendToAllAround(CCPacket packet, NetworkRegistry.TargetPoint position) {
        this.channel.get(Side.SERVER)
            .attr(FMLOutboundHandler.FML_MESSAGETARGET)
            .set(FMLOutboundHandler.OutboundTarget.ALLAROUNDPOINT);
        this.channel.get(Side.SERVER)
            .attr(FMLOutboundHandler.FML_MESSAGETARGETARGS)
            .set(position);
        this.channel.get(Side.SERVER)
            .writeAndFlush(packet);
    }

    public void sendToAll(CCPacket packet) {
        this.channel.get(Side.SERVER)
            .attr(FMLOutboundHandler.FML_MESSAGETARGET)
            .set(FMLOutboundHandler.OutboundTarget.ALL);
        this.channel.get(Side.SERVER)
            .writeAndFlush(packet);
    }

    public void sendToServer(CCPacket packet) {
        this.channel.get(Side.CLIENT)
            .attr(FMLOutboundHandler.FML_MESSAGETARGET)
            .set(FMLOutboundHandler.OutboundTarget.TOSERVER);
        this.channel.get(Side.CLIENT)
            .writeAndFlush(packet);
    }

    public void sendPacketToAllPlayersInRange(World world, CCPacket packet, int x, int z) {
        if (!world.isRemote) {
            for (Object tObject : world.playerEntities) {
                if (!(tObject instanceof EntityPlayerMP tPlayer)) {
                    break;
                }
                Chunk tChunk = world.getChunkFromBlockCoords(x, z);
                if (tPlayer.getServerForPlayer()
                    .getPlayerManager()
                    .isPlayerWatchingChunk(tPlayer, tChunk.xPosition, tChunk.zPosition)) {
                    sendToPlayer(packet, tPlayer);
                }
            }
        }
    }

    @Sharable
    private class HandlerShared extends SimpleChannelInboundHandler<CCPacket> {

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, CCPacket packet) {
            World world = FMLCommonHandler.instance()
                .getEffectiveSide()
                .isClient() ? getClientWorld() : null;

            encoders[packet.getPacketID()].process(world, packet);
        }

        @SideOnly(Side.CLIENT)
        private World getClientWorld() {
            return Minecraft.getMinecraft().theWorld;
        }
    }
}
